package com.qiming.ai.wecom;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.PageResult;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.LeadIntentLog;
import com.qiming.ai.entity.MktChannel;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.WecomConfig;
import com.qiming.ai.entity.WecomCustomerConfig;
import com.qiming.ai.entity.WecomCustomerContact;
import com.qiming.ai.entity.WecomAccessConfig;
import com.qiming.ai.entity.WecomCapabilityState;
import com.qiming.ai.entity.WecomCallbackState;
import com.qiming.ai.entity.WecomCustomerEvent;
import com.qiming.ai.entity.WecomGroupSendResult;
import com.qiming.ai.entity.WecomGroupSendTask;
import com.qiming.ai.entity.WecomInheritBatch;
import com.qiming.ai.entity.WecomInheritItem;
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
import com.qiming.ai.mapper.WecomInheritBatchMapper;
import com.qiming.ai.mapper.WecomInheritItemMapper;
import com.qiming.ai.mapper.WecomAccessConfigMapper;
import com.qiming.ai.mapper.WecomCapabilityStateMapper;
import com.qiming.ai.mapper.WecomCallbackStateMapper;
import com.qiming.ai.service.TodoService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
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
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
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
    /** 欢迎语补发任务标题前缀：回执同步时据此把发送结果回写到客户欢迎语状态 */
    private static final String WELCOME_TASK_PREFIX = "补发欢迎语：";
    private static final String STATUS_ACTIVE = "ACTIVE";
    private static final String STATUS_DELETED = "DELETED";
    private static final String STATUS_PENDING_VERIFY = "PENDING_VERIFY";

    private final WecomCustomerConfigMapper configMapper;
    private final WecomCustomerContactMapper contactMapper;
    private final WecomCustomerEventMapper eventMapper;
    private final WecomGroupSendTaskMapper groupTaskMapper;
    private final WecomGroupSendResultMapper groupResultMapper;
    private final WecomInheritBatchMapper inheritBatchMapper;
    private final WecomInheritItemMapper inheritItemMapper;
    private final WecomConfigMapper wecomConfigMapper;
    private final MktChannelMapper channelMapper;
    private final LeadMapper leadMapper;
    private final LeadIntentLogMapper intentLogMapper;
    private final SysUserMapper userMapper;
    private final TodoService todoService;
    private final WecomAccessConfigMapper accessConfigMapper;
    private final WecomCapabilityStateMapper capabilityStateMapper;
    private final WecomCallbackStateMapper callbackStateMapper;
    private final WecomProviderTokenService providerTokenService;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<WecomAccessCenterService> accessCenterProvider;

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
            if (followUsers > 0) {
                result.put("message", "客户联系接口连通正常，使用范围内有 " + followUsers + " 位成员");
                recordConfigStatus(orgId, "OK", "OK", "");
            } else {
                String message = "客户联系接口连通正常，但使用范围内暂无成员，请在企业微信管理后台「客户与上下游 → 客户联系 → 使用范围」添加成员";
                result.put("message", message);
                recordConfigStatus(orgId, "OK", "EMPTY", message);
            }
        } catch (Exception e) {
            result.put("apiOk", false);
            result.put("message", e.getMessage());
            boolean noPermission = e.getMessage() != null && (e.getMessage().contains("48001")
                    || e.getMessage().contains("48002") || e.getMessage().contains("60011")
                    || e.getMessage().contains("60111") || e.getMessage().contains("权限"));
            recordConfigStatus(orgId, noPermission ? "NO_PERMISSION" : "ERROR", null, e.getMessage());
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
        // 保存前按 get_follow_user_list 预校验：员工不在客户联系使用范围或成员账号不一致时，
        // 直接给出可读提示，避免把企微原始 60111 hint / 服务器 IP 透给用户
        Set<String> followUsers;
        try {
            followUsers = followUserIds(token);
        } catch (BizException e) {
            recordConfigStatus(orgId, "NO_PERMISSION", null, e.getMessage());
            throw e;
        }
        List<String> missing = new ArrayList<>();
        for (String raw : staffUserIds) {
            if (!notBlank(raw)) {
                continue;
            }
            String userId = raw.trim();
            if (!followUsers.contains(userId) && !containsIgnoreCase(followUsers, userId)) {
                SysUser staff = findStaffByWecomUserId(orgId, userId);
                missing.add(staff == null || staff.getName() == null || staff.getName().isBlank()
                        ? userId : staff.getName() + "（" + userId + "）");
            }
        }
        if (!missing.isEmpty()) {
            String message = "接待员工「" + String.join("、", missing)
                    + "」未加入企业微信客户联系使用范围，或成员账号与企业微信不一致（60111）："
                    + "请在企业微信管理后台「客户与上下游 → 客户联系 → 使用范围」中添加该成员，并核对成员账号后重试";
            recordConfigStatus(orgId, "OK", "NO_SCOPE", message);
            throw new BizException(message);
        }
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
            recordConfigStatus(orgId, "OK", "OK", "");
        } catch (BizException e) {
            String msg = e.getMessage() == null ? "" : e.getMessage();
            boolean scopeIssue = msg.contains("60111") || msg.contains("60011") || msg.contains("使用范围");
            recordConfigStatus(orgId, scopeIssue ? "OK" : "NO_PERMISSION", scopeIssue ? "NO_SCOPE" : null, msg);
            throw e;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("configId", data.path("config_id").asText(""));
        result.put("qrCode", data.path("qr_code").asText(""));
        return result;
    }

    private Set<String> followUserIds(String token) {
        JsonNode data = request(API + "/externalcontact/get_follow_user_list?access_token=" + encode(token), null);
        Set<String> ids = new LinkedHashSet<>();
        for (JsonNode item : data.path("follow_user")) {
            String userId = item.asText("");
            if (notBlank(userId)) {
                ids.add(userId.trim());
            }
        }
        return ids;
    }

    private boolean containsIgnoreCase(Set<String> values, String target) {
        for (String value : values) {
            if (value.equalsIgnoreCase(target)) {
                return true;
            }
        }
        return false;
    }

    private Set<String> followUserIdsQuietly(Long orgId) {
        try {
            WecomCustomerConfig config = config(orgId);
            if (config == null) {
                return null;
            }
            if (providerManaged(orgId)) {
                if (!providerTokenService.hasActiveAuth(orgId)) {
                    return null;
                }
            } else if (!notBlank(effectiveCorpId(orgId, config)) || !notBlank(config.getContactSecret())) {
                return null;
            }
            return followUserIds(customerToken(config));
        } catch (Exception e) {
            log.debug("wecom customer follow_user_list query skipped org={}: {}", orgId, e.getMessage());
            return null;
        }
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

    /**
     * 渠道接待员工下拉：按企业微信「客户联系使用范围」（get_follow_user_list）标记成员是否可选，
     * 前端只展示范围内员工，避免选到王婷这类未加入使用范围 / 成员账号不一致的员工触发 60111
     */
    public List<Map<String, Object>> channelStaffOptions(Long orgId) {
        List<Map<String, Object>> list = staffOptions(orgId);
        Set<String> followUsers = followUserIdsQuietly(orgId);
        boolean checked = followUsers != null;
        for (Map<String, Object> item : list) {
            String wecomUserId = String.valueOf(item.getOrDefault("wecomUserId", ""));
            item.put("inScope", checked ? (followUsers.contains(wecomUserId) || containsIgnoreCase(followUsers, wecomUserId)) : null);
        }
        return list;
    }

    // ==================== 回调：加好友入线索池 ====================

    public String verifyCallback(Long orgId, String signature, String timestamp, String nonce, String echostr) {
        WecomCustomerConfig config = resolveCallbackConfig(orgId, signature, timestamp, nonce, echostr);
        boolean activeReady = config != null && notBlank(config.getToken()) && notBlank(config.getEncodingAesKey());
        if (activeReady && WecomCrypto.verify(config.getToken(), timestamp, nonce, echostr, signature)) {
            if (!notBlank(echostr)) {
                return "ok";
            }
            try {
                return WecomCrypto.decrypt(config.getEncodingAesKey(), echostr);
            } catch (Exception e) {
                throw new BizException(400, "客户联系回调校验消息解密失败，请检查 EncodingAESKey");
            }
        }
        // 候选回调密钥验证：企微后台保存候选 Token/AESKey 时会请求当前回调 URL，验证通过后标记待激活密钥已验证
        String pendingPlain = verifyPendingEcho(orgId, signature, timestamp, nonce, echostr);
        if (pendingPlain != null) {
            return notBlank(echostr) ? pendingPlain : "ok";
        }
        if (!activeReady) {
            throw new BizException(403, "客户联系回调校验失败：请检查 Token 与 EncodingAESKey");
        }
        throw new BizException(403, "客户联系回调签名校验失败");
    }

    private List<WecomCallbackState> pendingCallbackStates(Long orgId) {
        LambdaQueryWrapper<WecomCallbackState> query = new LambdaQueryWrapper<WecomCallbackState>()
                .eq(WecomCallbackState::getCapability, "CUSTOMER_CONTACT")
                .isNotNull(WecomCallbackState::getPendingToken)
                .ne(WecomCallbackState::getPendingToken, "")
                .isNotNull(WecomCallbackState::getPendingAesKey)
                .ne(WecomCallbackState::getPendingAesKey, "");
        if (orgId != null) {
            query.eq(WecomCallbackState::getOrgId, orgId);
        }
        return callbackStateMapper.selectList(query);
    }

    private String verifyPendingEcho(Long orgId, String signature, String timestamp, String nonce, String echostr) {
        if (!notBlank(echostr) || !notBlank(signature)) {
            return null;
        }
        for (WecomCallbackState state : pendingCallbackStates(orgId)) {
            try {
                if (!WecomCrypto.verify(state.getPendingToken(), timestamp, nonce, echostr, signature)) {
                    continue;
                }
                String plain = WecomCrypto.decrypt(state.getPendingAesKey(), echostr);
                markPendingVerified(state);
                log.info("wecom pending callback echo verified org={}", state.getOrgId());
                return plain;
            } catch (Exception ignored) {
                // 继续尝试下一个候选密钥
            }
        }
        return null;
    }

    private boolean verifyPendingCallback(Long orgId, String signature, String timestamp, String nonce, String encrypt) {
        if (!notBlank(encrypt) || !notBlank(signature)) {
            return false;
        }
        for (WecomCallbackState state : pendingCallbackStates(orgId)) {
            try {
                if (!WecomCrypto.verify(state.getPendingToken(), timestamp, nonce, encrypt, signature)) {
                    continue;
                }
                WecomCrypto.decrypt(state.getPendingAesKey(), encrypt);
                markPendingVerified(state);
                log.info("wecom pending callback request verified org={}", state.getOrgId());
                return true;
            } catch (Exception ignored) {
                // 继续尝试下一个候选密钥
            }
        }
        return false;
    }

    private void markPendingVerified(WecomCallbackState state) {
        try {
            state.setPendingVerified(1);
            state.setLastTestAt(LocalDateTime.now());
            state.setLastError("");
            state.setUpdatedAt(LocalDateTime.now());
            callbackStateMapper.updateById(state);
        } catch (Exception ignored) {
            // 状态回写失败不影响回调验证
        }
    }

    public String handleCallback(Long orgId, String signature, String timestamp, String nonce, String xml) {
        // 错误响应必须返回真实 HTTP 状态，企微收到非 success 才会重试；统一吞成 200 success 会静默丢事件
        if (!WecomCrypto.isValidXml(xml)) {
            throw new BizException(400, "客户联系回调 XML 格式不合法");
        }
        String encrypt = WecomCrypto.extract(xml, "Encrypt");
        if (!notBlank(encrypt)) {
            throw new BizException(400, "客户联系回调 XML 缺少 Encrypt 节点");
        }
        WecomCustomerConfig config = resolveCallbackConfig(orgId, signature, timestamp, nonce, encrypt);
        boolean activeReady = config != null && notBlank(config.getToken()) && notBlank(config.getEncodingAesKey());
        if (!activeReady) {
            if (verifyPendingCallback(orgId, signature, timestamp, nonce, encrypt)) {
                return "success";
            }
            log.warn("wecom customer callback cannot resolve tenant signature={}", signature);
            throw new BizException(403, "客户联系回调签名校验失败或未匹配到企业配置");
        }
        if (!WecomCrypto.verify(config.getToken(), timestamp, nonce, encrypt, signature)) {
            if (verifyPendingCallback(orgId != null ? orgId : config.getOrgId(), signature, timestamp, nonce, encrypt)) {
                return "success";
            }
            log.warn("wecom customer callback signature mismatch org={}", config.getOrgId());
            throw new BizException(403, "客户联系回调签名校验失败");
        }
        String plain;
        try {
            plain = WecomCrypto.decrypt(config.getEncodingAesKey(), encrypt);
        } catch (Exception e) {
            if (verifyPendingCallback(config.getOrgId(), signature, timestamp, nonce, encrypt)) {
                return "success";
            }
            log.warn("wecom customer callback decrypt failed org={}: {}", config.getOrgId(), e.getMessage());
            throw new BizException(400, "客户联系回调消息解密失败，请检查 EncodingAESKey");
        }
        String receiveId = WecomCrypto.receiveId(config.getEncodingAesKey(), encrypt);
        String corpId = effectiveCorpId(config.getOrgId(), config);
        if (notBlank(corpId) && notBlank(receiveId) && !receiveId.equals(corpId)) {
            log.warn("wecom customer callback receiveId mismatch org={} receiveId={}", config.getOrgId(), receiveId);
        }
        return processDecryptedExternalContact(config.getOrgId(), plain);
    }

    /**
     * 统一回调入口（/api/wecom/callback）收到的客户联系事件：
     * 企微可能把「客户联系」change_external_contact 事件也推到自建应用的统一接收消息回调，
     * 此时加密 Token/AES 与客户联系配置相同，但 WecomService 按签名只能匹配到同 Token 的微信客服配置（可能是别的机构），
     * 因此这里按解密后的 corpId / ToUserName 找到真正配置了客户联系的机构，再走同一套入池与欢迎语流程。
     */
    public String handleSharedCallbackEvent(String plain, String corpId, String receiveId) {
        if (!notBlank(plain)) {
            return "success";
        }
        String eventType = WecomCrypto.extract(plain, "Event");
        String infoType = WecomCrypto.extract(plain, "InfoType");
        String changeType = WecomCrypto.extract(plain, "ChangeType");
        String externalUserId = WecomCrypto.extract(plain, "ExternalUserID");
        boolean customerEvent = "change_external_contact".equalsIgnoreCase(eventType)
                || "change_external_contact".equalsIgnoreCase(infoType)
                || (!notBlank(eventType) && isExternalContactChange(changeType) && notBlank(externalUserId));
        if (!customerEvent) {
            return "success";
        }
        Long orgId = resolveCustomerOrgForSharedEvent(plain, corpId, receiveId);
        if (orgId == null) {
            log.warn("wecom customer shared callback cannot resolve org corp={} receiveId={}", corpId, receiveId);
            throw new BizException(400, "客户联系回调未匹配到对应的机构配置，请检查客户联系企业ID配置");
        }
        return processDecryptedExternalContact(orgId, plain);
    }

    private Long resolveCustomerOrgForSharedEvent(String plain, String corpId, String receiveId) {
        List<String> targets = new ArrayList<>();
        for (String value : new String[]{corpId, receiveId,
                WecomCrypto.extract(plain, "ToUserName"), WecomCrypto.extract(plain, "AuthCorpId")}) {
            if (notBlank(value) && !targets.contains(value.trim())) {
                targets.add(value.trim());
            }
        }
        if (targets.isEmpty()) {
            return null;
        }
        List<WecomCustomerConfig> configs = configMapper.selectList(new LambdaQueryWrapper<WecomCustomerConfig>()
                        .eq(WecomCustomerConfig::getEnabled, 1)
                        .orderByAsc(WecomCustomerConfig::getId)).stream()
                .filter(item -> !providerManaged(item.getOrgId()))
                .filter(item -> notBlank(item.getToken()) && notBlank(item.getEncodingAesKey()))
                .toList();
        for (String target : targets) {
            for (WecomCustomerConfig item : configs) {
                if (target.equalsIgnoreCase(effectiveCorpId(item.getOrgId(), item))) {
                    return item.getOrgId();
                }
            }
        }
        // 只有一个启用了客户联系私钥配置的机构时兜底，避免历史单机构部署事件丢失
        return configs.size() == 1 ? configs.get(0).getOrgId() : null;
    }

    private boolean isExternalContactChange(String changeType) {
        if (!notBlank(changeType)) {
            return false;
        }
        String value = changeType.trim().toLowerCase();
        return value.contains("external_contact") || value.contains("external_user") || value.contains("follow_user");
    }

    private String processDecryptedExternalContact(Long orgId, String plain) {
        if (orgId == null || !notBlank(plain)) {
            return "success";
        }
        String eventType = WecomCrypto.extract(plain, "Event");
        String infoType = WecomCrypto.extract(plain, "InfoType");
        String changeType = WecomCrypto.extract(plain, "ChangeType");
        String staffUserId = WecomCrypto.extract(plain, "UserID");
        String externalUserId = WecomCrypto.extract(plain, "ExternalUserID");
        boolean customerEvent = "change_external_contact".equalsIgnoreCase(eventType)
                || "change_external_contact".equalsIgnoreCase(infoType)
                || (isExternalContactChange(changeType) && notBlank(externalUserId));
        if (!customerEvent) {
            log.debug("wecom customer callback ignored org={} event={} infoType={}", orgId, eventType, infoType);
            return "success";
        }
        if (!notBlank(eventType)) {
            eventType = "change_external_contact";
        }
        String state = WecomCrypto.extract(plain, "State");
        String welcomeCode = WecomCrypto.extract(plain, "WelcomeCode");
        String createTime = WecomCrypto.extract(plain, "CreateTime");
        // 客户联系事件 XML 没有独立 event_id：用原始 XML 的 SHA-256 作为幂等键，重试内容一致即可去重
        String eventKey = "xml:" + sha256(plain);
        final Long tenantId = orgId;
        if (!recordEvent(tenantId, eventKey, eventType, changeType, externalUserId, staffUserId, state, plain)) {
            return "success";
        }
        // 能力停用 / 解除接入期间：事件仍返回 200 success 并落回调日志，但不执行业务处理，避免企微重试风暴
        WecomAccessConfig accessConfig = accessConfigMapper.selectOne(new LambdaQueryWrapper<WecomAccessConfig>()
                .eq(WecomAccessConfig::getOrgId, tenantId).last("limit 1"));
        WecomCapabilityState capState = capabilityStateMapper.selectOne(new LambdaQueryWrapper<WecomCapabilityState>()
                .eq(WecomCapabilityState::getOrgId, tenantId)
                .eq(WecomCapabilityState::getCapability, "CUSTOMER_CONTACT").last("limit 1"));
        if ((accessConfig != null && "DISCONNECTED".equalsIgnoreCase(safe(accessConfig.getStatus())))
                || (capState != null && capState.getEnabled() != null && capState.getEnabled() == 0)) {
            log.info("wecom customer callback recorded but processing paused org={} changeType={} external={}",
                    tenantId, changeType, externalUserId);
            return "success";
        }
        try {
            callbackExecutor.submit(() -> processExternalEvent(tenantId, changeType, externalUserId,
                    staffUserId, state, welcomeCode, createTime));
        } catch (Exception e) {
            log.warn("wecom customer callback dispatch failed org={}: {}", tenantId, e.getMessage());
            throw new BizException(500, "客户联系回调处理繁忙，请稍后重试");
        }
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
            String message = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
            if (message.contains("duplicate") || message.contains("unique")) {
                log.debug("wecom customer event duplicated org={} key={}", orgId, eventKey);
                return false;
            }
            log.warn("wecom customer event record failed org={} key={}: {}", orgId, eventKey, e.getMessage());
            throw new BizException(500, "客户联系回调事件保存失败，请稍后重试");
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
        String corpId = effectiveCorpId(orgId, config);
        String lockKey = orgId + ":" + mode + ":" + corpId + ":" + safe(externalUserId) + ":" + safe(staffUserId);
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
            LambdaQueryWrapper<WecomCustomerContact> contactQuery = new LambdaQueryWrapper<WecomCustomerContact>()
                    .eq(WecomCustomerContact::getOrgId, orgId)
                    .eq(WecomCustomerContact::getAccessMode, mode)
                    .eq(WecomCustomerContact::getExternalUserId, externalUserId)
                    .eq(WecomCustomerContact::getStaffUserId, staffUserId);
            if (notBlank(corpId)) {
                contactQuery.eq(WecomCustomerContact::getCorpId, corpId);
            }
            WecomCustomerContact contact = contactMapper.selectOne(contactQuery.last("limit 1"));
            boolean contactNew = contact == null;
            // 手动同步不能把已判定「非好友/已删除」的旧关系重新激活；只有新的回调加好友事件才恢复 ACTIVE
            boolean keepDeleted = !fromCallback && contact != null
                    && STATUS_DELETED.equalsIgnoreCase(safe(contact.getStatus()));
            boolean newlyAdded = contactNew || (!keepDeleted && !STATUS_ACTIVE.equals(contact.getStatus()));
            LocalDateTime now = LocalDateTime.now();
            if (contact == null) {
                contact = new WecomCustomerContact();
                contact.setOrgId(orgId);
                contact.setCorpId(corpId);
                contact.setAccessMode(mode);
                contact.setExternalUserId(externalUserId);
                contact.setStaffUserId(staffUserId);
                contact.setCreatedAt(now);
            }
            if (notBlank(corpId)) {
                contact.setCorpId(corpId);
            }
            if (!notBlank(contact.getPublicToken())) {
                contact.setPublicToken(UUID.randomUUID().toString().replace("-", ""));
            }
            if (!keepDeleted) {
                contact.setStatus(active ? STATUS_ACTIVE : STATUS_PENDING_VERIFY);
            }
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

        static WelcomeResult pending(String message) {
            return new WelcomeResult("PENDING", message == null ? "" : message);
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
        // 同步范围必须是企业微信「客户联系使用范围」内的全部成员（get_follow_user_list），
        // 不能只遍历平台 sys_user 里维护了 wecom_userid 的员工，否则其他企微成员名下的客户永远拉不回来
        Set<String> followUsers;
        try {
            followUsers = followUserIds(token);
        } catch (BizException e) {
            recordConfigStatus(orgId, "NO_PERMISSION", null, e.getMessage());
            throw e;
        }
        int synced = 0;
        int leadsCreated = 0;
        int errors = 0;
        String lastError = "";
        for (String wecomUserId : followUsers) {
            List<ContactSyncItem> items = null;
            try {
                // 批量接口一次最多 100 条，700+ 客户也只需要少量请求，避免逐个 externalcontact/get 超时
                items = fetchMemberContactsByBatch(token, wecomUserId);
            } catch (Exception e) {
                log.warn("wecom customer batch get failed org={} staff={}, fallback to list: {}",
                        orgId, wecomUserId, e.getMessage());
            }
            if (items == null) {
                try {
                    items = fetchMemberContactsByList(token, wecomUserId);
                } catch (Exception e) {
                    errors++;
                    lastError = e.getMessage();
                    log.warn("wecom customer list failed org={} staff={}: {}", orgId, wecomUserId, e.getMessage());
                    continue;
                }
            }
            for (ContactSyncItem item : items) {
                String externalId = item.externalUserId();
                try {
                    ContactDetail detail = item.detail();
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
        if (followUsers.isEmpty()) {
            recordConfigStatus(orgId, "OK", "EMPTY", "客户联系使用范围内暂无成员");
        } else if (errors > 0 && synced == 0 && notBlank(lastError)) {
            boolean scopeIssue = lastError.contains("60111") || lastError.contains("60011")
                    || lastError.contains("使用范围");
            recordConfigStatus(orgId, scopeIssue ? "OK" : "NO_PERMISSION",
                    scopeIssue ? "NO_SCOPE" : null, lastError);
        } else if (errors == 0) {
            recordConfigStatus(orgId, "OK", "OK", "");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("synced", synced);
        result.put("leadsCreated", leadsCreated);
        result.put("errors", errors);
        result.put("staffCount", followUsers.size());
        result.put("lastSyncAt", config.getLastSyncAt());
        return result;
    }

    private record ContactSyncItem(String externalUserId, ContactDetail detail) {
    }

    /**
     * 批量拉取指定成员的客户详情（/externalcontact/batch/get_by_user，每页最多 100 条）
     */
    private List<ContactSyncItem> fetchMemberContactsByBatch(String token, String wecomUserId) {
        List<ContactSyncItem> items = new ArrayList<>();
        String cursor = "";
        for (int page = 0; page < 500; page++) {
            ObjectNode body = objectMapper.createObjectNode();
            body.putArray("userid_list").add(wecomUserId);
            body.put("cursor", cursor);
            body.put("limit", 100);
            String url = API + "/externalcontact/batch/get_by_user?access_token=" + encode(token)
                    + "&userid_list=" + encode(wecomUserId)
                    + (cursor.isEmpty() ? "" : "&cursor=" + encode(cursor))
                    + "&limit=100";
            JsonNode data = request(url, body);
            for (JsonNode item : data.path("external_contact_list")) {
                JsonNode ext = item.path("external_contact");
                String externalId = ext.path("external_userid").asText("");
                if (!notBlank(externalId)) {
                    continue;
                }
                String name = ext.path("name").asText("");
                JsonNode follow = item.path("follow_info");
                String remark = follow.path("remark").asText("");
                if (!notBlank(name) && notBlank(remark)) {
                    name = remark;
                }
                String state = follow.path("state").asText("");
                int addWay = follow.path("add_way").asInt(0);
                long createtime = follow.path("createtime").asLong(0);
                LocalDateTime addTime = createtime > 0
                        ? LocalDateTime.ofInstant(Instant.ofEpochSecond(createtime), ZoneId.systemDefault()) : null;
                items.add(new ContactSyncItem(externalId, new ContactDetail(name, state, addWay, addTime)));
            }
            // 以 next_cursor 是否为空判断是否还有下一页（has_more 在不同版本里可能是 boolean 或 0/1）
            String next = data.path("next_cursor").asText("");
            if (!notBlank(next) || next.equals(cursor)) {
                break;
            }
            cursor = next;
        }
        return items;
    }

    /**
     * 兜底：批量接口不可用时按成员逐个拉取客户列表与详情
     */
    private List<ContactSyncItem> fetchMemberContactsByList(String token, String wecomUserId) {
        List<ContactSyncItem> items = new ArrayList<>();
        JsonNode data = request(API + "/externalcontact/list?access_token=" + encode(token)
                + "&userid=" + encode(wecomUserId), null);
        for (JsonNode item : data.path("external_userid")) {
            String externalId = item.asText("");
            if (!notBlank(externalId)) {
                continue;
            }
            items.add(new ContactSyncItem(externalId, fetchExternalContact(token, externalId, wecomUserId)));
        }
        return items;
    }

    /**
     * 补发欢迎语：WelcomeCode 只有加好友事件后 20 秒有效且只能用一次，过期后无法再用 send_welcome_msg 补发。
     * 这里改为按现有欢迎语配置创建一个「单客户企业群发」任务，由接待员工在企业微信客户端「群发助手」确认发送，
     * 并同步创建平台待办提醒；回执同步时会把结果回写到客户欢迎语状态。
     */
    public Map<String, Object> resendWelcome(Long orgId, Long contactId, Long userId) {
        WecomCustomerConfig config = requireApiConfig(orgId);
        if (contactId == null) {
            throw new BizException("客户记录不存在");
        }
        WecomCustomerContact contact = contactMapper.selectOne(new LambdaQueryWrapper<WecomCustomerContact>()
                .eq(WecomCustomerContact::getOrgId, orgId)
                .eq(WecomCustomerContact::getId, contactId)
                .last("limit 1"));
        if (contact == null) {
            throw new BizException("客户记录不存在");
        }
        if (!STATUS_ACTIVE.equalsIgnoreCase(safe(contact.getStatus()))) {
            throw new BizException("该客户已删除或不是好友，无法补发欢迎语");
        }
        if (!notBlank(contact.getStaffUserId())) {
            throw new BizException("该客户缺少接待员工信息，无法补发欢迎语");
        }
        String token = customerToken(config);
        MktChannel channel = null;
        if (contact.getChannelId() != null) {
            channel = channelMapper.selectById(contact.getChannelId());
        }
        if (channel == null) {
            String code = notBlank(contact.getState()) ? contact.getState() : contact.getChannelCode();
            if (notBlank(code)) {
                channel = channelMapper.selectOne(new LambdaQueryWrapper<MktChannel>()
                        .eq(MktChannel::getOrgId, orgId)
                        .eq(MktChannel::getCode, code.trim())
                        .last("limit 1"));
            }
        }
        String text = channel != null && notBlank(channel.getWelcomeText())
                ? channel.getWelcomeText() : safe(config.getWelcomeText());
        if (!notBlank(text)) {
            text = "您好，欢迎添加企业微信，后续由我为您服务～";
        }
        String link = channel != null && notBlank(channel.getWelcomeLink())
                ? channel.getWelcomeLink() : safe(config.getWelcomeLink());
        if (!notBlank(link) && channel != null && notBlank(channel.getCode())) {
            link = trimSlash(publicBaseUrl) + "/c/" + channel.getCode();
        }
        link = appendContactToken(link, contact.getPublicToken(), channel);
        String target = notBlank(contact.getName()) ? contact.getName().trim() : "客户" + tail(contact.getExternalUserId());
        if (target.length() > 20) {
            target = target.substring(0, 20);
        }
        String mode = notBlank(contact.getAccessMode()) ? contact.getAccessMode() : accessMode(orgId);
        LocalDateTime now = LocalDateTime.now();
        SysUser staff = contact.getStaffId() == null ? null : userMapper.selectById(contact.getStaffId());
        if (staff == null) {
            staff = findStaffByWecomUserId(orgId, contact.getStaffUserId());
        }
        WecomGroupSendTask task;
        try {
            task = createGroupSendChunk(orgId, token, userId, contact.getStaffUserId(), staff,
                    List.of(contact), WELCOME_TASK_PREFIX + target, text, "点击查看详情", "", link, now);
        } catch (BizException e) {
            markWelcome(orgId, mode, contact.getExternalUserId(), contact.getStaffUserId(),
                    WelcomeResult.failed(e.getMessage()));
            throw e;
        } catch (Exception e) {
            String reason = e.getMessage() == null ? "创建欢迎语补发任务失败" : e.getMessage();
            markWelcome(orgId, mode, contact.getExternalUserId(), contact.getStaffUserId(),
                    WelcomeResult.failed(reason));
            throw new BizException(502, "创建欢迎语补发任务失败：" + reason);
        }
        remindStaff(orgId, task, staff);
        boolean failed = task.getFailedCount() != null && task.getFailedCount() > 0;
        markWelcome(orgId, mode, contact.getExternalUserId(), contact.getStaffUserId(),
                failed ? WelcomeResult.failed("企业微信创建补发任务失败")
                        : WelcomeResult.pending("已创建补发任务，请执行员工在企业微信客户端「群发助手」确认发送"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("taskId", task.getId());
        result.put("status", task.getStatus());
        result.put("message", failed
                ? "补发任务创建失败，请检查客户好友状态"
                : "已创建欢迎语补发任务，请执行员工在企业微信客户端「群发助手」确认发送");
        return result;
    }

    public PageResult<Map<String, Object>> listContacts(Long orgId, String keyword, Long staffId, String status,
                                                        long page, long size) {
        long pageNo = Math.max(1, page);
        long pageSize = Math.min(100, Math.max(1, size));
        LambdaQueryWrapper<WecomCustomerContact> query = new LambdaQueryWrapper<WecomCustomerContact>()
                .eq(WecomCustomerContact::getOrgId, orgId)
                .eq(notBlank(status), WecomCustomerContact::getStatus, status)
                .eq(staffId != null, WecomCustomerContact::getStaffId, staffId);
        WecomCustomerConfig contactConfig = config(orgId);
        String currentCorpId = contactConfig == null ? "" : safe(effectiveCorpId(orgId, contactConfig));
        if (notBlank(currentCorpId) && !"ARCHIVED".equalsIgnoreCase(status)) {
            query.and(w -> w.eq(WecomCustomerContact::getCorpId, currentCorpId)
                    .or().isNull(WecomCustomerContact::getCorpId)
                    .or().eq(WecomCustomerContact::getCorpId, ""));
        }
        String kw = text(keyword).trim();
        if (!kw.isEmpty()) {
            // 关键词要同时命中客户昵称、企微账号、客户手机号，以及对应线索的孩子/家长/手机号/历史号码
            List<Long> matchedLeadIds = leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                            .select(Lead::getId)
                            .eq(Lead::getOrgId, orgId)
                            .eq(Lead::getDeleted, 0)
                            .and(w -> w.like(Lead::getChildName, kw)
                                    .or().like(Lead::getParentName, kw)
                                    .or().like(Lead::getPhone, kw)
                                    .or().like(Lead::getPhoneHistory, kw))
                            .last("limit 1000")).stream()
                    .map(Lead::getId).filter(Objects::nonNull).toList();
            query.and(w -> {
                w.like(WecomCustomerContact::getName, kw)
                        .or().like(WecomCustomerContact::getExternalUserId, kw)
                        .or().like(WecomCustomerContact::getPhone, kw);
                if (!matchedLeadIds.isEmpty()) {
                    w.or().in(WecomCustomerContact::getLeadId, matchedLeadIds);
                }
            });
        }
        Long total = contactMapper.selectCount(query);
        long totalCount = total == null ? 0 : total;
        List<WecomCustomerContact> contacts = totalCount == 0 ? List.of()
                : contactMapper.selectList(query
                        .orderByDesc(WecomCustomerContact::getId)
                        .last("limit " + pageSize + " offset " + ((pageNo - 1) * pageSize)));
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
        List<Map<String, Object>> rows = new ArrayList<>();
        for (WecomCustomerContact contact : contacts) {
            Lead lead = contact.getLeadId() == null ? null : leads.get(contact.getLeadId());
            rows.add(contactView(contact, lead, channels, users));
        }
        return new PageResult<>(totalCount, rows);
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
        String previewLink = body == null ? "" : text(body.get("linkUrl"));
        result.put("perCustomerLink", isChannelLandingLink(orgId, previewLink) && !hasCcParam(previewLink));
        return result;
    }

    private List<WecomCustomerContact> eligibleContacts(Long orgId, Map<String, Object> body) {
        LambdaQueryWrapper<WecomCustomerContact> query = new LambdaQueryWrapper<WecomCustomerContact>()
                .eq(WecomCustomerContact::getOrgId, orgId)
                .eq(WecomCustomerContact::getStatus, STATUS_ACTIVE)
                .isNotNull(WecomCustomerContact::getLeadId)
                .orderByDesc(WecomCustomerContact::getId);
        WecomCustomerConfig groupConfig = config(orgId);
        String currentCorpId = groupConfig == null ? "" : safe(effectiveCorpId(orgId, groupConfig));
        if (notBlank(currentCorpId)) {
            query.and(w -> w.eq(WecomCustomerContact::getCorpId, currentCorpId)
                    .or().isNull(WecomCustomerContact::getCorpId)
                    .or().eq(WecomCustomerContact::getCorpId, ""));
        }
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
        // 渠道落地页链接（/c/渠道码）需要按客户拼上各自的 cc 匿名令牌，落地页填手机号时才能合并到当前客户；
        // 企微群发接口一个任务只能带一个链接，因此落地页链接按「一位客户一个任务」创建，其他链接仍按员工批量
        boolean perCustomerLink = isChannelLandingLink(orgId, linkUrl) && !hasCcParam(linkUrl);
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
            if (perCustomerLink) {
                for (WecomCustomerContact contact : staffContacts) {
                    try {
                        String contactLink = appendGroupContactToken(linkUrl.trim(), contact);
                        if (contactLink.length() > 500) {
                            throw new BizException("群发链接过长，请缩短后再试");
                        }
                        WecomGroupSendTask task = createGroupSendChunk(orgId, token, userId, staffUserId, staff,
                                List.of(contact), title, content, linkTitle, picUrl, contactLink, now);
                        remindStaff(orgId, task, staff);
                        created.add(groupSendTaskView(task, staffMap));
                    } catch (Exception e) {
                        errors.add(staffUserId + "：" + e.getMessage());
                        log.warn("wecom group send create failed org={} staff={} external={}: {}",
                                orgId, staffUserId, contact.getExternalUserId(), e.getMessage());
                    }
                }
                continue;
            }
            for (int from = 0; from < staffContacts.size(); from += GROUP_SEND_BATCH_LIMIT) {
                List<WecomCustomerContact> chunk = staffContacts.subList(from,
                        Math.min(staffContacts.size(), from + GROUP_SEND_BATCH_LIMIT));
                try {
                    WecomGroupSendTask task = createGroupSendChunk(orgId, token, userId, staffUserId, staff,
                            chunk, title, content, linkTitle, picUrl, linkUrl, now);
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
        result.put("perCustomerLink", perCustomerLink);
        result.put("message", perCustomerLink
                ? "已按客户生成 " + created.size() + " 个专属链接群发任务，请对应员工在企业微信客户端「群发助手」确认发送"
                : "已创建 " + created.size() + " 个群发任务，请对应员工在企业微信客户端「群发助手」确认发送");
        return result;
    }

    private WecomGroupSendTask createGroupSendChunk(Long orgId, String token, Long userId, String staffUserId,
                                                    SysUser staff, List<WecomCustomerContact> chunk, String title,
                                                    String content, String linkTitle, String picUrl, String linkUrl,
                                                    LocalDateTime now) throws Exception {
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
        WecomCustomerConfig taskConfig = config(orgId);
        task.setCorpId(taskConfig == null ? "" : safe(effectiveCorpId(orgId, taskConfig)));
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
        return task;
    }

    private boolean isChannelLandingLink(Long orgId, String linkUrl) {
        return landingChannelCode(orgId, linkUrl) != null;
    }

    private boolean hasCcParam(String linkUrl) {
        return linkUrl != null && linkUrl.matches(".*[?&]cc=.*");
    }

    private String landingChannelCode(Long orgId, String linkUrl) {
        if (!notBlank(linkUrl)) {
            return null;
        }
        try {
            String path = URI.create(linkUrl.trim()).getPath();
            if (path == null) {
                return null;
            }
            int idx = path.indexOf("/c/");
            if (idx < 0) {
                return null;
            }
            String code = path.substring(idx + 3);
            int slash = code.indexOf('/');
            if (slash >= 0) {
                code = code.substring(0, slash);
            }
            if (!notBlank(code)) {
                return null;
            }
            MktChannel channel = channelMapper.selectOne(new LambdaQueryWrapper<MktChannel>()
                    .eq(MktChannel::getOrgId, orgId)
                    .eq(MktChannel::getCode, code.trim().toUpperCase())
                    .last("limit 1"));
            return channel == null ? null : channel.getCode();
        } catch (Exception e) {
            return null;
        }
    }

    /** 群发落地页链接：给当前客户拼上 cc=publicToken，落地页填手机号时合并到该客户对应线索，不重复建线索 */
    private String appendGroupContactToken(String linkUrl, WecomCustomerContact contact) {
        String token = contact.getPublicToken();
        if (!notBlank(token)) {
            token = UUID.randomUUID().toString().replace("-", "");
            contact.setPublicToken(token);
            contact.setUpdatedAt(LocalDateTime.now());
            contactMapper.updateById(contact);
        }
        return linkUrl + (linkUrl.contains("?") ? "&" : "?") + "cc=" + encode(token);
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
                // 企微回执明确返回「客户不是好友」：把该员工与该客户的客户关系标记为已删除，
                // 后续群发预览/创建只取 ACTIVE 关系，不会反复命中失效客户
                if (providerStatus == 2 && notBlank(task.getSenderUserId())) {
                    contactMapper.update(null, new LambdaUpdateWrapper<WecomCustomerContact>()
                            .eq(WecomCustomerContact::getOrgId, task.getOrgId())
                            .eq(WecomCustomerContact::getStaffUserId, task.getSenderUserId())
                            .eq(WecomCustomerContact::getExternalUserId, externalId)
                            .set(WecomCustomerContact::getStatus, STATUS_DELETED)
                            .set(WecomCustomerContact::getUpdatedAt, now));
                    log.info("wecom group send not friend, contact marked deleted org={} staff={} external={}",
                            task.getOrgId(), task.getSenderUserId(), externalId);
                }
                // 补发欢迎语任务：把发送结果回写到客户欢迎语状态
                if (task.getTitle() != null && task.getTitle().startsWith(WELCOME_TASK_PREFIX)
                        && notBlank(task.getSenderUserId())) {
                    String welcomeStatus = "SENT".equals(sendStatus) ? "SUCCESS"
                            : ("FAILED".equals(sendStatus) ? "FAILED" : "PENDING");
                    String welcomeError = "SUCCESS".equals(welcomeStatus) ? ""
                            : ("FAILED".equals(welcomeStatus) ? failReason
                            : "待执行员工在企业微信客户端「群发助手」确认发送");
                    if (welcomeError.length() > 300) {
                        welcomeError = welcomeError.substring(0, 300);
                    }
                    contactMapper.update(null, new LambdaUpdateWrapper<WecomCustomerContact>()
                            .eq(WecomCustomerContact::getOrgId, task.getOrgId())
                            .eq(WecomCustomerContact::getStaffUserId, task.getSenderUserId())
                            .eq(WecomCustomerContact::getExternalUserId, externalId)
                            .set(WecomCustomerContact::getWelcomeStatus, welcomeStatus)
                            .set(WecomCustomerContact::getWelcomeError, welcomeError)
                            .set(WecomCustomerContact::getWelcomeAt, now)
                            .set(WecomCustomerContact::getUpdatedAt, now));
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

    // ==================== 企微客户 / 客户群继承（离职继承 / 在职继承） ====================

    private static final String INHERIT_RESIGNED = "RESIGNED";
    private static final String INHERIT_ON_JOB = "ON_JOB";

    public Map<String, Object> inheritPreview(Long orgId, Map<String, Object> body) {
        Long handoverStaffId = longValue(body == null ? null : body.get("handoverStaffId"));
        String inheritType = normalizeInheritType(body == null ? null : body.get("inheritType"));
        SysUser handover = requireInheritStaff(orgId, handoverStaffId, "原员工");
        String handoverUserId = safe(handover.getWecomUserId()).trim();
        if (handoverUserId.isEmpty()) {
            throw new BizException("原员工未绑定企业微信成员账号");
        }
        WecomCustomerConfig config = requireApiConfig(orgId);
        String token = customerToken(config);
        Set<String> externalIds = new LinkedHashSet<>();
        try {
            if (INHERIT_RESIGNED.equals(inheritType)) {
                collectUnassignedExternalIds(token, handoverUserId, externalIds);
            } else {
                collectExternalIdsByUser(token, handoverUserId, externalIds);
            }
        } catch (BizException e) {
            throw new BizException("读取待继承客户失败：" + e.getMessage());
        }
        Map<String, WecomCustomerContact> contactByExternal = new LinkedHashMap<>();
        for (WecomCustomerContact contact : contactMapper.selectList(new LambdaQueryWrapper<WecomCustomerContact>()
                .eq(WecomCustomerContact::getOrgId, orgId)
                .eq(WecomCustomerContact::getStaffUserId, handoverUserId)
                .in(WecomCustomerContact::getStatus, List.of(STATUS_ACTIVE, "PENDING_VERIFY")))) {
            WecomCustomerContact current = contactByExternal.get(contact.getExternalUserId());
            if (current == null || !STATUS_ACTIVE.equals(current.getStatus())) {
                contactByExternal.put(contact.getExternalUserId(), contact);
            }
        }
        List<Long> leadIds = contactByExternal.values().stream().map(WecomCustomerContact::getLeadId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, Lead> leads = new LinkedHashMap<>();
        if (!leadIds.isEmpty()) {
            for (Lead lead : leadMapper.selectBatchIds(leadIds)) {
                leads.put(lead.getId(), lead);
            }
        }
        List<Map<String, Object>> customers = new ArrayList<>();
        for (String externalId : externalIds) {
            WecomCustomerContact contact = contactByExternal.get(externalId);
            Lead lead = contact == null || contact.getLeadId() == null ? null : leads.get(contact.getLeadId());
            String title = lead == null ? "" : (notBlank(lead.getParentName()) ? lead.getParentName()
                    : (notBlank(lead.getChildName()) ? lead.getChildName() : ""));
            if (title.isBlank()) {
                title = contact == null ? "" : safe(contact.getName());
            }
            if (title.isBlank()) {
                title = "客户 " + externalId.substring(Math.max(0, externalId.length() - 6));
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("externalUserId", externalId);
            row.put("title", title);
            row.put("contactId", contact == null ? null : contact.getId());
            row.put("leadId", contact == null ? null : contact.getLeadId());
            row.put("childName", lead == null ? "" : safe(lead.getChildName()));
            row.put("parentName", lead == null ? "" : safe(lead.getParentName()));
            row.put("phone", lead == null ? (contact == null ? "" : safe(contact.getPhone())) : safe(lead.getPhone()));
            row.put("stage", lead == null ? "" : safe(lead.getStage()));
            row.put("signed", lead != null && "SIGNED".equalsIgnoreCase(safe(lead.getStage())));
            customers.add(row);
        }
        List<Map<String, Object>> groups = new ArrayList<>();
        String groupError = "";
        try {
            collectInheritGroupChats(token, handoverUserId, groups);
        } catch (BizException e) {
            groupError = e.getMessage();
        }
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("customerCount", customers.size());
        counts.put("groupCount", groups.size());
        Set<String> alternateIds = new LinkedHashSet<>();
        try {
            if (INHERIT_RESIGNED.equals(inheritType)) {
                collectExternalIdsByUser(token, handoverUserId, alternateIds);
            } else {
                collectUnassignedExternalIds(token, handoverUserId, alternateIds);
            }
        } catch (Exception ignored) {
            // 另一类接口仅用于诊断提示，失败不影响当前预览
        }
        Long platformCount = contactMapper.selectCount(new LambdaQueryWrapper<WecomCustomerContact>()
                .eq(WecomCustomerContact::getOrgId, orgId)
                .eq(WecomCustomerContact::getStaffUserId, handoverUserId)
                .eq(WecomCustomerContact::getStatus, STATUS_ACTIVE));
        long platformCustomerCount = platformCount == null ? 0L : platformCount;
        List<String> warnings = new ArrayList<>();
        if (externalIds.isEmpty()) {
            if (!alternateIds.isEmpty()) {
                warnings.add(INHERIT_RESIGNED.equals(inheritType)
                        ? "该员工在企微客户列表（在职状态）中有 " + alternateIds.size() + " 位客户，请改选「在职继承」再预览"
                        : "该员工在企微待分配离职成员列表中有 " + alternateIds.size() + " 位客户，请改选「离职继承」再预览");
            }
            if (platformCustomerCount > 0) {
                warnings.add("平台有 " + platformCustomerCount + " 条该员工的企微客户关系记录，但企微接口未返回客户："
                        + "请确认员工在客户联系使用范围、客户已在企微确认为客户，或客户已删除/转出");
            } else {
                warnings.add("该员工在平台没有企微客户联系关系记录；继承只针对企业微信「客户联系」外部联系人，"
                        + "不包含线索池线索、微信客服会话客户或普通微信好友");
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("inheritType", inheritType);
        result.put("handoverStaffId", handover.getId());
        result.put("handoverName", safe(handover.getName()));
        result.put("handoverUserId", handoverUserId);
        result.put("customers", customers);
        result.put("groups", groups);
        result.put("counts", counts);
        result.put("groupError", groupError);
        result.put("warnings", warnings);
        result.put("apiCustomerCount", externalIds.size());
        result.put("platformCustomerCount", platformCustomerCount);
        result.put("otherTypeCount", alternateIds.size());
        return result;
    }

    public Map<String, Object> createInheritBatch(Long orgId, Long operatorId, Map<String, Object> body) {
        Long handoverStaffId = longValue(body == null ? null : body.get("handoverStaffId"));
        Long takeoverStaffId = longValue(body == null ? null : body.get("takeoverStaffId"));
        String inheritType = normalizeInheritType(body == null ? null : body.get("inheritType"));
        if (handoverStaffId == null || takeoverStaffId == null) {
            throw new BizException("请选择原员工和接替员工");
        }
        if (Objects.equals(handoverStaffId, takeoverStaffId)) {
            throw new BizException("原员工和接替员工不能是同一人");
        }
        SysUser handover = requireInheritStaff(orgId, handoverStaffId, "原员工");
        SysUser takeover = requireInheritStaff(orgId, takeoverStaffId, "接替员工");
        if ("DISABLED".equalsIgnoreCase(safe(takeover.getStatus()))) {
            throw new BizException("接替员工已停用，请选择在职员工");
        }
        String takeoverRole = safe(takeover.getRole()).toUpperCase();
        if (List.of("PARENT", "PLATFORM_ADMIN").contains(takeoverRole)) {
            throw new BizException("接替员工必须是机构在职员工");
        }
        String handoverUserId = safe(handover.getWecomUserId()).trim();
        String takeoverUserId = safe(takeover.getWecomUserId()).trim();
        if (handoverUserId.isEmpty()) {
            throw new BizException("原员工未绑定企业微信成员账号");
        }
        if (takeoverUserId.isEmpty()) {
            throw new BizException("接替员工未绑定企业微信成员账号");
        }
        if (handoverUserId.equals(takeoverUserId)) {
            throw new BizException("原员工与接替员工绑定的是同一个企业微信成员账号（" + handoverUserId
                    + "），请先修正成员映射或选择其他接替员工");
        }
        WecomCustomerConfig config = requireApiConfig(orgId);
        String token = customerToken(config);
        Map<String, Object> preview = inheritPreview(orgId, body);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> previewCustomers = (List<Map<String, Object>>) preview.get("customers");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> previewGroups = (List<Map<String, Object>>) preview.get("groups");
        if (previewCustomers.isEmpty() && previewGroups.isEmpty()) {
            throw new BizException("当前没有可继承的客户或客户群");
        }
        LocalDateTime now = LocalDateTime.now();
        WecomInheritBatch batch = new WecomInheritBatch();
        batch.setOrgId(orgId);
        batch.setInheritType(inheritType);
        batch.setHandoverUserid(handoverUserId);
        batch.setHandoverStaffId(handoverStaffId);
        batch.setHandoverName(safe(handover.getName()));
        batch.setTakeoverUserid(takeoverUserId);
        batch.setTakeoverStaffId(takeoverStaffId);
        batch.setTakeoverName(safe(takeover.getName()));
        batch.setStatus("PROCESSING");
        batch.setCustomerTotal(0);
        batch.setCustomerSuccess(0);
        batch.setCustomerWaiting(0);
        batch.setCustomerRefused(0);
        batch.setCustomerFailed(0);
        batch.setGroupTotal(0);
        batch.setGroupSuccess(0);
        batch.setGroupFailed(0);
        batch.setCreatedBy(operatorId);
        batch.setCreatedAt(now);
        batch.setUpdatedAt(now);
        inheritBatchMapper.insert(batch);

        Map<String, Map<String, Object>> previewByExternal = new LinkedHashMap<>();
        for (Map<String, Object> row : previewCustomers) {
            String ext = safe(String.valueOf(row.get("externalUserId"))).trim();
            if (!ext.isEmpty()) {
                previewByExternal.put(ext, row);
            }
            Long leadId = longValue(row.get("leadId"));
            if (leadId != null) {
                transferLeadOwner(orgId, leadId, takeoverStaffId, now);
            }
        }
        // 离职员工名下待确认的企微群发任务无法再由原员工确认，统一置为过期
        if (INHERIT_RESIGNED.equals(inheritType)) {
            groupTaskMapper.update(null, new LambdaUpdateWrapper<WecomGroupSendTask>()
                    .eq(WecomGroupSendTask::getOrgId, orgId)
                    .eq(WecomGroupSendTask::getSenderUserId, handoverUserId)
                    .in(WecomGroupSendTask::getStatus, List.of("WAITING_STAFF_CONFIRM", "SENDING"))
                    .set(WecomGroupSendTask::getStatus, "EXPIRED")
                    .set(WecomGroupSendTask::getUpdatedAt, now));
        }
        // 分配客户（每批最多 100 个）
        List<String> externalIds = previewCustomers.stream()
                .map(row -> safe(String.valueOf(row.get("externalUserId"))).trim())
                .filter(id -> !id.isEmpty()).distinct().toList();
        for (int from = 0; from < externalIds.size(); from += GROUP_SEND_BATCH_LIMIT) {
            List<String> chunk = externalIds.subList(from, Math.min(externalIds.size(), from + GROUP_SEND_BATCH_LIMIT));
            ObjectNode req = objectMapper.createObjectNode();
            req.put("handover_userid", handoverUserId);
            req.put("takeover_userid", takeoverUserId);
            ArrayNode array = req.putArray("external_userid");
            chunk.forEach(array::add);
            String path = INHERIT_RESIGNED.equals(inheritType)
                    ? "/externalcontact/resigned/transfer_customer" : "/externalcontact/transfer_customer";
            Map<String, String> failMap = new LinkedHashMap<>();
            try {
                JsonNode data = callPost(token, path, req);
                for (JsonNode node : data.path("customer")) {
                    String ext = node.path("external_userid").asText("");
                    int errcode = node.path("errcode").asInt(0);
                    if (!ext.isEmpty() && errcode != 0) {
                        failMap.put(ext, customerError(errcode, node.path("errmsg").asText("")));
                    }
                }
                for (JsonNode node : data.path("fail_list")) {
                    String ext = node.isTextual() ? node.asText("") : node.path("external_userid").asText("");
                    if (!ext.isEmpty()) {
                        failMap.putIfAbsent(ext, "企业微信拒绝分配该客户");
                    }
                }
            } catch (BizException e) {
                for (String ext : chunk) {
                    failMap.put(ext, e.getMessage());
                }
            }
            for (String ext : chunk) {
                Map<String, Object> info = previewByExternal.get(ext);
                WecomInheritItem item = new WecomInheritItem();
                item.setOrgId(orgId);
                item.setBatchId(batch.getId());
                item.setItemType("CUSTOMER");
                item.setTargetId(ext);
                item.setTitle(info == null ? "客户 " + ext.substring(Math.max(0, ext.length() - 6))
                        : safe(String.valueOf(info.get("title"))));
                item.setLeadId(info == null ? null : longValue(info.get("leadId")));
                item.setContactId(info == null ? null : longValue(info.get("contactId")));
                item.setStatus(failMap.containsKey(ext) ? "FAILED" : "WAITING");
                item.setFailReason(failMap.getOrDefault(ext, ""));
                item.setCreatedAt(now);
                item.setUpdatedAt(now);
                inheritItemMapper.insert(item);
            }
        }
        // 分配客户群（每批最多 100 个）
        List<Map<String, Object>> groups = previewGroups;
        List<String> chatIds = groups.stream()
                .map(row -> safe(String.valueOf(row.get("chatId"))).trim())
                .filter(id -> !id.isEmpty()).distinct().toList();
        Map<String, String> groupTitleById = new LinkedHashMap<>();
        for (Map<String, Object> row : groups) {
            String chatId = safe(String.valueOf(row.get("chatId"))).trim();
            if (!chatId.isEmpty()) {
                groupTitleById.put(chatId, safe(String.valueOf(row.get("title"))));
            }
        }
        for (int from = 0; from < chatIds.size(); from += GROUP_SEND_BATCH_LIMIT) {
            List<String> chunk = chatIds.subList(from, Math.min(chatIds.size(), from + GROUP_SEND_BATCH_LIMIT));
            ObjectNode req = objectMapper.createObjectNode();
            ArrayNode list = req.putArray("chat_id_list");
            chunk.forEach(list::add);
            req.put("new_owner", takeoverUserId);
            String path = INHERIT_RESIGNED.equals(inheritType)
                    ? "/externalcontact/resigned/transfer_groupchat" : "/externalcontact/groupchat/onjob_transfer";
            Map<String, String> failMap = new LinkedHashMap<>();
            try {
                JsonNode data = callPost(token, path, req);
                for (JsonNode node : data.path("failed")) {
                    String chatId = node.path("chat_id").asText("");
                    if (!chatId.isEmpty()) {
                        int errcode = node.path("errcode").asInt(0);
                        failMap.put(chatId, "客户群继承失败" + (errcode != 0 ? "（错误码 " + errcode + "）" : ""));
                    }
                }
            } catch (BizException e) {
                for (String chatId : chunk) {
                    failMap.put(chatId, e.getMessage());
                }
            }
            for (String chatId : chunk) {
                WecomInheritItem item = new WecomInheritItem();
                item.setOrgId(orgId);
                item.setBatchId(batch.getId());
                item.setItemType("GROUP");
                item.setTargetId(chatId);
                String title = groupTitleById.getOrDefault(chatId, "");
                item.setTitle(title.isBlank() ? "客户群 " + chatId.substring(Math.max(0, chatId.length() - 6)) : title);
                item.setStatus(failMap.containsKey(chatId) ? "FAILED" : "SUCCESS");
                item.setFailReason(failMap.getOrDefault(chatId, ""));
                item.setTakeoverTime(failMap.containsKey(chatId) ? null : now);
                item.setCreatedAt(now);
                item.setUpdatedAt(now);
                inheritItemMapper.insert(item);
            }
        }
        recomputeInheritBatch(orgId, batch.getId());
        Map<String, Object> detail = inheritBatchDetail(orgId, batch.getId());
        detail.put("message", "已发起企微继承：客户 " + externalIds.size() + " 位、客户群 " + chatIds.size()
                + " 个；客户需在微信确认或等待自动接替，可稍后同步结果");
        return detail;
    }

    public List<Map<String, Object>> listInheritBatches(Long orgId) {
        List<WecomInheritBatch> batches = inheritBatchMapper.selectList(new LambdaQueryWrapper<WecomInheritBatch>()
                .eq(WecomInheritBatch::getOrgId, orgId)
                .orderByDesc(WecomInheritBatch::getId)
                .last("limit 50"));
        return batches.stream().map(this::inheritBatchView).toList();
    }

    public Map<String, Object> inheritBatchDetail(Long orgId, Long batchId) {
        WecomInheritBatch batch = requireInheritBatch(orgId, batchId);
        Map<String, Object> view = inheritBatchView(batch);
        List<WecomInheritItem> items = inheritItemMapper.selectList(new LambdaQueryWrapper<WecomInheritItem>()
                .eq(WecomInheritItem::getOrgId, orgId)
                .eq(WecomInheritItem::getBatchId, batchId)
                .orderByAsc(WecomInheritItem::getId));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (WecomInheritItem item : items) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", item.getId());
            row.put("itemType", safe(item.getItemType()));
            row.put("targetId", safe(item.getTargetId()));
            row.put("title", safe(item.getTitle()));
            row.put("leadId", item.getLeadId());
            row.put("contactId", item.getContactId());
            row.put("status", safe(item.getStatus()));
            row.put("takeoverTime", item.getTakeoverTime());
            row.put("failReason", safe(item.getFailReason()));
            row.put("updatedAt", item.getUpdatedAt());
            rows.add(row);
        }
        view.put("items", rows);
        return view;
    }

    public Map<String, Object> syncInheritBatch(Long orgId, Long batchId) {
        WecomInheritBatch batch = requireInheritBatch(orgId, batchId);
        WecomCustomerConfig config = requireApiConfig(orgId);
        String token = customerToken(config);
        List<WecomInheritItem> items = inheritItemMapper.selectList(new LambdaQueryWrapper<WecomInheritItem>()
                .eq(WecomInheritItem::getOrgId, orgId)
                .eq(WecomInheritItem::getBatchId, batchId));
        boolean hasWaiting = items.stream().anyMatch(item -> "CUSTOMER".equals(item.getItemType())
                && "WAITING".equals(item.getStatus()));
        if (hasWaiting) {
            Map<String, JsonNode> resultMap = fetchInheritTransferResult(token, batch);
            for (WecomInheritItem item : items) {
                if (!"CUSTOMER".equals(item.getItemType()) || !"WAITING".equals(item.getStatus())) {
                    continue;
                }
                JsonNode node = resultMap.get(item.getTargetId());
                if (node != null) {
                    applyInheritTransferStatus(orgId, batch, item, node);
                }
            }
        }
        recomputeInheritBatch(orgId, batchId);
        return inheritBatchDetail(orgId, batchId);
    }

    @Scheduled(fixedDelay = 600000, initialDelay = 180000)
    public void scheduledSyncInheritBatches() {
        List<WecomInheritBatch> batches = inheritBatchMapper.selectList(new LambdaQueryWrapper<WecomInheritBatch>()
                .eq(WecomInheritBatch::getStatus, "PROCESSING")
                .orderByAsc(WecomInheritBatch::getId)
                .last("limit 50"));
        for (WecomInheritBatch batch : batches) {
            try {
                Map<String, Object> result = syncInheritBatch(batch.getOrgId(), batch.getId());
                WecomAccessCenterService center = accessCenterProvider.getIfAvailable();
                if (center != null) {
                    int success = (result.get("customerSuccess") instanceof Number c ? c.intValue() : 0)
                            + (result.get("groupSuccess") instanceof Number g ? g.intValue() : 0);
                    int failed = (result.get("customerFailed") instanceof Number c ? c.intValue() : 0)
                            + (result.get("groupFailed") instanceof Number g ? g.intValue() : 0);
                    center.recordScheduledSync(batch.getOrgId(), "INHERIT", success, failed, "");
                }
            } catch (Exception e) {
                log.debug("scheduled wecom inherit sync skipped batch={} org={}: {}",
                        batch.getId(), batch.getOrgId(), e.getMessage());
            }
        }
    }

    private Map<String, JsonNode> fetchInheritTransferResult(String token, WecomInheritBatch batch) {
        Map<String, JsonNode> map = new LinkedHashMap<>();
        String cursor = "";
        String path = INHERIT_RESIGNED.equals(batch.getInheritType())
                ? "/externalcontact/resigned/transfer_result" : "/externalcontact/transfer_result";
        for (int page = 0; page < 20; page++) {
            ObjectNode req = objectMapper.createObjectNode();
            req.put("handover_userid", safe(batch.getHandoverUserid()));
            req.put("takeover_userid", safe(batch.getTakeoverUserid()));
            req.put("cursor", cursor);
            JsonNode data = callPost(token, path, req);
            for (JsonNode node : data.path("customer")) {
                String ext = node.path("external_userid").asText("");
                if (!ext.isEmpty()) {
                    map.put(ext, node);
                }
            }
            String next = data.path("next_cursor").asText("");
            if (next.isEmpty() || next.equals(cursor)) {
                break;
            }
            cursor = next;
        }
        return map;
    }

    private void applyInheritTransferStatus(Long orgId, WecomInheritBatch batch, WecomInheritItem item, JsonNode node) {
        int status = node.path("status").asInt(0);
        long takeoverSeconds = node.path("takeover_time").asLong(0);
        LocalDateTime takeoverTime = takeoverSeconds > 0
                ? LocalDateTime.ofInstant(Instant.ofEpochSecond(takeoverSeconds), ZoneId.systemDefault()) : null;
        LocalDateTime now = LocalDateTime.now();
        if (status == 1) {
            applyInheritSuccess(orgId, batch, item);
            item.setStatus("SUCCESS");
            item.setTakeoverTime(takeoverTime == null ? now : takeoverTime);
            item.setFailReason("");
            item.setUpdatedAt(now);
            inheritItemMapper.updateById(item);
        } else if (status == 2) {
            item.setTakeoverTime(takeoverTime);
            item.setUpdatedAt(now);
            inheritItemMapper.updateById(item);
        } else if (status == 3) {
            item.setStatus("REFUSED");
            item.setFailReason("客户拒绝接替，请接替员工在企业微信重新添加");
            item.setUpdatedAt(now);
            inheritItemMapper.updateById(item);
            createInheritReaddTodo(orgId, batch, item);
        } else if (status == 4) {
            item.setStatus("FAILED");
            item.setFailReason("接替成员客户达到上限");
            item.setUpdatedAt(now);
            inheritItemMapper.updateById(item);
        } else if (status == 5) {
            item.setStatus("FAILED");
            item.setFailReason("无接替记录（可能已不是好友或已转移）");
            item.setUpdatedAt(now);
            inheritItemMapper.updateById(item);
        }
    }

    private void applyInheritSuccess(Long orgId, WecomInheritBatch batch, WecomInheritItem item) {
        LocalDateTime now = LocalDateTime.now();
        String externalId = item.getTargetId();
        List<WecomCustomerContact> oldContacts = contactMapper.selectList(new LambdaQueryWrapper<WecomCustomerContact>()
                .eq(WecomCustomerContact::getOrgId, orgId)
                .eq(WecomCustomerContact::getExternalUserId, externalId)
                .eq(WecomCustomerContact::getStaffUserId, batch.getHandoverUserid()));
        WecomCustomerContact source = oldContacts.stream()
                .filter(c -> STATUS_ACTIVE.equals(c.getStatus())).findFirst()
                .orElse(oldContacts.isEmpty() ? null : oldContacts.get(0));
        for (WecomCustomerContact old : oldContacts) {
            if (!"TRANSFERRED".equals(old.getStatus())) {
                old.setStatus("TRANSFERRED");
                old.setUpdatedAt(now);
                contactMapper.updateById(old);
            }
        }
        Long leadId = item.getLeadId() != null ? item.getLeadId() : (source == null ? null : source.getLeadId());
        Lead lead = leadId == null ? null : leadMapper.selectById(leadId);
        String accessMode = accessMode(orgId);
        WecomCustomerContact target = contactMapper.selectOne(new LambdaQueryWrapper<WecomCustomerContact>()
                .eq(WecomCustomerContact::getOrgId, orgId)
                .eq(WecomCustomerContact::getAccessMode, accessMode)
                .eq(WecomCustomerContact::getExternalUserId, externalId)
                .eq(WecomCustomerContact::getStaffUserId, batch.getTakeoverUserid())
                .last("limit 1"));
        if (target == null) {
            target = new WecomCustomerContact();
            target.setOrgId(orgId);
            target.setAccessMode(accessMode);
            target.setExternalUserId(externalId);
            target.setStaffUserId(batch.getTakeoverUserid());
            target.setStaffId(batch.getTakeoverStaffId());
            target.setLeadId(leadId);
            if (source != null) {
                target.setChannelId(source.getChannelId());
                target.setChannelCode(source.getChannelCode());
                target.setState(source.getState());
                target.setAddWay(source.getAddWay());
                target.setName(notBlank(source.getName()) ? source.getName() : (lead == null ? "" : safe(lead.getParentName())));
                target.setPhone(notBlank(source.getPhone()) ? source.getPhone() : (lead == null ? "" : safe(lead.getPhone())));
                target.setPublicToken(notBlank(source.getPublicToken()) ? source.getPublicToken() : UUID.randomUUID().toString().replace("-", ""));
                target.setAddTime(source.getAddTime() == null ? now : source.getAddTime());
            } else {
                target.setName(lead == null ? "" : safe(lead.getParentName()));
                target.setPhone(lead == null ? "" : safe(lead.getPhone()));
                target.setPublicToken(UUID.randomUUID().toString().replace("-", ""));
                target.setAddTime(now);
            }
            target.setWelcomeStatus("SKIPPED");
            target.setWelcomeError("客户继承转入");
            target.setLastInteractionAt(now);
            target.setStatus(STATUS_ACTIVE);
            target.setCreatedAt(now);
            target.setUpdatedAt(now);
            contactMapper.insert(target);
        } else {
            target.setStatus(STATUS_ACTIVE);
            target.setStaffId(batch.getTakeoverStaffId());
            if (target.getLeadId() == null) {
                target.setLeadId(leadId);
            }
            if (!notBlank(target.getPhone())) {
                target.setPhone(source != null && notBlank(source.getPhone()) ? source.getPhone()
                        : (lead == null ? "" : safe(lead.getPhone())));
            }
            target.setLastInteractionAt(now);
            target.setUpdatedAt(now);
            contactMapper.updateById(target);
        }
        item.setContactId(target.getId());
        if (lead != null) {
            lead.setOwnerId(batch.getTakeoverStaffId());
            lead.setUpdatedAt(now);
            leadMapper.updateById(lead);
        }
    }

    private void transferLeadOwner(Long orgId, Long leadId, Long takeoverStaffId, LocalDateTime now) {
        Lead lead = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(Lead::getId, leadId)
                .eq(Lead::getDeleted, 0)
                .last("limit 1"));
        if (lead == null) {
            return;
        }
        lead.setOwnerId(takeoverStaffId);
        lead.setUpdatedAt(now);
        leadMapper.updateById(lead);
    }

    private void createInheritReaddTodo(Long orgId, WecomInheritBatch batch, WecomInheritItem item) {
        if (batch.getTakeoverStaffId() == null) {
            return;
        }
        try {
            todoService.upsertPending(orgId, null, "WECOM_INHERIT_READD",
                    "企微客户拒绝继承，请重新添加",
                    "客户「" + safe(item.getTitle()) + "」拒绝了企微继承，请接替员工在企业微信中重新添加该客户。",
                    "WECOM_INHERIT_ITEM", item.getId(), batch.getTakeoverStaffId(),
                    LocalDateTime.now().plusDays(1));
        } catch (Exception e) {
            log.warn("wecom inherit readd todo failed org={} item={}: {}", orgId, item.getId(), e.getMessage());
        }
    }

    private void recomputeInheritBatch(Long orgId, Long batchId) {
        WecomInheritBatch batch = requireInheritBatch(orgId, batchId);
        List<WecomInheritItem> items = inheritItemMapper.selectList(new LambdaQueryWrapper<WecomInheritItem>()
                .eq(WecomInheritItem::getOrgId, orgId)
                .eq(WecomInheritItem::getBatchId, batchId));
        int cTotal = 0, cSuccess = 0, cWaiting = 0, cRefused = 0, cFailed = 0;
        int gTotal = 0, gSuccess = 0, gFailed = 0;
        for (WecomInheritItem item : items) {
            String status = safe(item.getStatus());
            if ("GROUP".equals(item.getItemType())) {
                gTotal++;
                if ("SUCCESS".equals(status)) {
                    gSuccess++;
                } else if ("FAILED".equals(status)) {
                    gFailed++;
                }
                continue;
            }
            cTotal++;
            switch (status) {
                case "SUCCESS" -> cSuccess++;
                case "REFUSED" -> cRefused++;
                case "FAILED" -> cFailed++;
                default -> cWaiting++;
            }
        }
        batch.setCustomerTotal(cTotal);
        batch.setCustomerSuccess(cSuccess);
        batch.setCustomerWaiting(cWaiting);
        batch.setCustomerRefused(cRefused);
        batch.setCustomerFailed(cFailed);
        batch.setGroupTotal(gTotal);
        batch.setGroupSuccess(gSuccess);
        batch.setGroupFailed(gFailed);
        if (cWaiting > 0) {
            batch.setStatus("PROCESSING");
        } else if (cSuccess + gSuccess == 0) {
            batch.setStatus("FAILED");
        } else if (cRefused + cFailed + gFailed > 0) {
            batch.setStatus("PARTIAL");
        } else {
            batch.setStatus("DONE");
        }
        batch.setUpdatedAt(LocalDateTime.now());
        inheritBatchMapper.updateById(batch);
    }

    private Map<String, Object> inheritBatchView(WecomInheritBatch batch) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", batch.getId());
        view.put("inheritType", notBlank(batch.getInheritType()) ? batch.getInheritType() : INHERIT_RESIGNED);
        view.put("handoverStaffId", batch.getHandoverStaffId());
        view.put("handoverName", safe(batch.getHandoverName()));
        view.put("handoverUserid", safe(batch.getHandoverUserid()));
        view.put("takeoverStaffId", batch.getTakeoverStaffId());
        view.put("takeoverName", safe(batch.getTakeoverName()));
        view.put("takeoverUserid", safe(batch.getTakeoverUserid()));
        view.put("status", safe(batch.getStatus()));
        view.put("customerTotal", nvl(batch.getCustomerTotal()));
        view.put("customerSuccess", nvl(batch.getCustomerSuccess()));
        view.put("customerWaiting", nvl(batch.getCustomerWaiting()));
        view.put("customerRefused", nvl(batch.getCustomerRefused()));
        view.put("customerFailed", nvl(batch.getCustomerFailed()));
        view.put("groupTotal", nvl(batch.getGroupTotal()));
        view.put("groupSuccess", nvl(batch.getGroupSuccess()));
        view.put("groupFailed", nvl(batch.getGroupFailed()));
        view.put("createdAt", batch.getCreatedAt());
        view.put("updatedAt", batch.getUpdatedAt());
        return view;
    }

    private WecomInheritBatch requireInheritBatch(Long orgId, Long batchId) {
        WecomInheritBatch batch = inheritBatchMapper.selectOne(new LambdaQueryWrapper<WecomInheritBatch>()
                .eq(WecomInheritBatch::getOrgId, orgId)
                .eq(WecomInheritBatch::getId, batchId)
                .last("limit 1"));
        if (batch == null) {
            throw new BizException("继承批次不存在");
        }
        return batch;
    }

    private SysUser requireInheritStaff(Long orgId, Long staffId, String label) {
        if (staffId == null) {
            throw new BizException("请选择" + label);
        }
        SysUser staff = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getId, staffId)
                .last("limit 1"));
        if (staff == null) {
            throw new BizException(label + "不存在");
        }
        return staff;
    }

    private String normalizeInheritType(Object raw) {
        String value = raw == null ? "" : String.valueOf(raw).trim().toUpperCase();
        if (value.isEmpty() || INHERIT_RESIGNED.equals(value)) {
            return INHERIT_RESIGNED;
        }
        if (INHERIT_ON_JOB.equals(value)) {
            return INHERIT_ON_JOB;
        }
        throw new BizException("继承类型只支持离职继承或在职继承");
    }

    private Long longValue(Object raw) {
        if (raw == null) {
            return null;
        }
        String value = String.valueOf(raw).trim();
        if (value.isEmpty() || "null".equals(value)) {
            return null;
        }
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private int nvl(Integer value) {
        return value == null ? 0 : value;
    }

    private void collectUnassignedExternalIds(String token, String handoverUserId, Set<String> result) {
        for (int page = 0; page < 20; page++) {
            ObjectNode req = objectMapper.createObjectNode();
            req.put("page_id", page);
            req.put("page_size", 1000);
            JsonNode data = callPost(token, "/externalcontact/get_unassigned_list", req);
            JsonNode info = data.path("info");
            boolean any = false;
            for (JsonNode node : info) {
                any = true;
                if (handoverUserId.equals(node.path("handover_userid").asText(""))) {
                    String ext = node.path("external_userid").asText("");
                    if (!ext.isEmpty()) {
                        result.add(ext);
                    }
                }
            }
            boolean isLast = data.path("is_last").asBoolean(false);
            if (isLast || !any) {
                break;
            }
        }
    }

    private void collectExternalIdsByUser(String token, String handoverUserId, Set<String> result) {
        String url = API + "/externalcontact/list?access_token=" + encode(token) + "&userid=" + encode(handoverUserId);
        JsonNode data = request(url, null);
        for (JsonNode node : data.path("external_userid")) {
            String ext = node.asText("");
            if (!ext.isEmpty()) {
                result.add(ext);
            }
        }
    }

    private void collectInheritGroupChats(String token, String handoverUserId, List<Map<String, Object>> groups) {
        String cursor = "";
        Set<String> seen = new LinkedHashSet<>();
        for (int page = 0; page < 20; page++) {
            ObjectNode req = objectMapper.createObjectNode();
            ObjectNode ownerFilter = req.putObject("owner_filter");
            ownerFilter.putArray("userid_list").add(handoverUserId);
            req.put("cursor", cursor);
            req.put("limit", 100);
            JsonNode data = callPost(token, "/externalcontact/groupchat/list", req);
            for (JsonNode node : data.path("group_chat_list")) {
                String chatId = node.path("chat_id").asText("");
                if (chatId.isEmpty() || !seen.add(chatId)) {
                    continue;
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("chatId", chatId);
                row.put("title", "客户群 " + chatId.substring(Math.max(0, chatId.length() - 6)));
                row.put("status", node.path("status").asInt(0));
                groups.add(row);
            }
            String next = data.path("next_cursor").asText("");
            if (next.isEmpty() || next.equals(cursor)) {
                break;
            }
            cursor = next;
        }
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
            throw new BizException(502, "企业微信客户联系接口请求失败，请稍后重试");
        }
    }

    /**
     * 企微错误码统一转成可读中文：不拼接原始 errmsg / hint / 服务器 IP，原始内容只写服务端日志
     */
    private String customerError(int errcode, String errmsg) {
        return switch (errcode) {
            case 48001 -> "应用未授权「客户联系」接口权限（48001），请在企微后台「客户与上下游 → 客户联系 → 可调用接口的应用」中配置本应用";
            case 48002 -> "当前应用无权限调用「客户联系」接口（48002），请检查可调用应用与成员使用范围";
            case 60011 -> "无权限访问该成员或客户（60011），请确认员工在企业微信客户联系使用范围内";
            case 60111 -> "员工未加入企业微信客户联系使用范围，或成员账号与企业微信不一致（60111）：请在企业微信管理后台「客户与上下游 → 客户联系 → 使用范围」中添加该成员并核对成员账号";
            case 84061 -> "企业未开通客户联系能力或客户联系 Secret 不正确（84061）";
            case 301002 -> "客户联系 Secret 无效（301002）";
            default -> "企业微信客户联系接口错误（错误码 " + errcode + "），请稍后重试或联系管理员";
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
