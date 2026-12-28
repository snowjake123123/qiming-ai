package com.qiming.ai.wecom;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.*;
import com.qiming.ai.mapper.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 企业微信接入中心：统一主体、能力配置、预检、回调密钥候选激活、健康巡检、同步历史、更换主体与配置回滚。
 * 采用“统一配置层 + 旧表兼容”的方式，旧服务继续读取 wecom_config / wecom_customer_config。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WecomAccessCenterService {

    private static final String API = "https://qyapi.weixin.qq.com/cgi-bin";
    private static final String SELF = "SELF";
    private static final String PROVIDER = "PROVIDER";

    private static final String CAP_ADDRESS_BOOK = "ADDRESS_BOOK";
    private static final String CAP_CUSTOMER_CONTACT = "CUSTOMER_CONTACT";
    private static final String CAP_WECOM_KF = "WECOM_KF";
    private static final String CAP_WECOM_APP_CALLBACK = "WECOM_APP";

    private static final List<String> CAPABILITIES = List.of(CAP_ADDRESS_BOOK, CAP_CUSTOMER_CONTACT, CAP_WECOM_KF);

    private final WecomConfigMapper wecomConfigMapper;
    private final WecomCustomerConfigMapper customerConfigMapper;
    private final WecomCustomerContactMapper contactMapper;
    private final WecomCustomerEventMapper eventMapper;
    private final WecomGroupSendTaskMapper groupTaskMapper;
    private final SysUserMapper userMapper;
    private final WecomAccessConfigMapper accessMapper;
    private final WecomCapabilityStateMapper capabilityMapper;
    private final WecomCallbackStateMapper callbackMapper;
    private final WecomConfigAuditMapper auditMapper;
    private final WecomConfigSnapshotMapper snapshotMapper;
    private final WecomSyncLogMapper syncLogMapper;
    private final WecomProviderAuthMapper providerAuthMapper;
    private final SysOrgSyncConfigMapper orgSyncConfigMapper;
    private final SysOrgSyncLogMapper orgSyncLogMapper;
    private final WecomDepartmentMapper wecomDepartmentMapper;
    private final WecomInheritBatchMapper inheritBatchMapper;
    private final WecomService wecomService;
    private final WecomCustomerService customerService;
    private final WecomProviderTokenService providerTokenService;
    private final ObjectMapper objectMapper;

    @Value("${qiming.public-base-url:https://www.doudouteng.com/qiming}")
    private String publicBaseUrl;

    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final Map<Long, Long> lastHealthCheckAt = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();

    // ==================== 公共：配置读取与概览 ====================

    public WecomAccessConfig ensureAccessConfig(Long orgId) {
        WecomAccessConfig access = accessMapper.selectOne(new LambdaQueryWrapper<WecomAccessConfig>()
                .eq(WecomAccessConfig::getOrgId, orgId).last("limit 1"));
        WecomConfig wc = wecomService.config(orgId);
        WecomCustomerConfig cc = customerConfig(orgId);
        if (access == null) {
            access = new WecomAccessConfig();
            access.setOrgId(orgId);
            boolean provider = wc != null && PROVIDER.equalsIgnoreCase(safe(wc.getAccessMode()));
            access.setAccessMode(provider ? PROVIDER : SELF);
            access.setMode(wc == null ? "WECOM" : wecomService.mode(wc));
            String corpId = selfCorp(wc, cc);
            access.setCorpId(corpId);
            access.setStatus(provider ? (providerTokenService.hasActiveAuth(orgId) ? "ACTIVE" : "PENDING") : "ACTIVE");
            access.setEnabled(1);
            access.setVersion(1);
            access.setCreatedAt(LocalDateTime.now());
            access.setUpdatedAt(LocalDateTime.now());
            accessMapper.insert(access);
        } else if (!notBlank(access.getCorpId()) && notBlank(selfCorp(wc, cc))) {
            access.setCorpId(selfCorp(wc, cc));
            access.setUpdatedAt(LocalDateTime.now());
            accessMapper.updateById(access);
        }
        return access;
    }

    private WecomCustomerConfig customerConfig(Long orgId) {
        return customerConfigMapper.selectOne(new LambdaQueryWrapper<WecomCustomerConfig>()
                .eq(WecomCustomerConfig::getOrgId, orgId).last("limit 1"));
    }

    public Map<String, Object> overview(Long orgId) {
        WecomAccessConfig access = ensureAccessConfig(orgId);
        WecomConfig wc = wecomService.config(orgId);
        WecomCustomerConfig cc = customerConfig(orgId);
        boolean provider = isProvider(orgId, wc, access);
        WecomProviderAuth auth = provider ? providerTokenService.activeAuthByOrg(orgId) : null;
        String corpId = effectiveCorpId(orgId, access, wc, cc, provider, auth);
        String corpName = notBlank(access.getCorpName()) ? access.getCorpName()
                : (auth != null && notBlank(auth.getCorpName()) ? auth.getCorpName() : "");

        Map<String, Object> entity = new LinkedHashMap<>();
        entity.put("corpId", corpId);
        entity.put("corpName", corpName);
        entity.put("accessMode", provider ? PROVIDER : SELF);
        entity.put("mode", wc == null ? safe(access.getMode(), "WECOM") : wecomService.mode(wc));
        entity.put("status", safe(access.getStatus(), "ACTIVE"));
        entity.put("enabled", access.getEnabled() == null ? 1 : access.getEnabled());
        entity.put("providerManaged", provider);
        entity.put("providerAuthorized", provider && auth != null);
        entity.put("providerCorpName", auth == null ? "" : safe(auth.getCorpName()));
        entity.put("providerCorpId", auth == null ? "" : safe(auth.getAuthorizedCorpId()));
        entity.put("lastCheckAt", access.getLastCheckAt());
        entity.put("lastError", safe(access.getLastError()));
        entity.put("version", access.getVersion() == null ? 1 : access.getVersion());
        entity.put("disconnected", "DISCONNECTED".equalsIgnoreCase(safe(access.getStatus())));
        entity.put("configured", provider ? auth != null : notBlank(corpId));

        List<Map<String, Object>> capabilities = new ArrayList<>();
        capabilities.add(addressBookView(orgId, wc, cc, provider, auth, corpId));
        capabilities.add(customerContactView(orgId, wc, cc, provider, auth, corpId));
        capabilities.add(wecomKfView(orgId, wc, provider, auth, corpId));

        List<Map<String, Object>> callbacks = new ArrayList<>();
        callbacks.add(callbackView(orgId, CAP_CUSTOMER_CONTACT, provider, auth, wc, cc));
        callbacks.add(callbackView(orgId, CAP_WECOM_APP_CALLBACK, provider, auth, wc, cc));

        Map<String, Object> providerInfo = providerInfo(orgId, provider, auth, access);
        List<Map<String, Object>> providerCapabilities = providerCapabilityMatrix(provider, auth, capabilities, callbacks, providerInfo);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("entity", entity);
        result.put("provider", providerInfo);
        result.put("providerCapabilities", providerCapabilities);
        result.put("organization", organizationSummary(orgId));
        result.put("capabilities", capabilities);
        result.put("callbacks", callbacks);
        result.put("issues", issues(orgId, wc, cc, provider, auth, corpId, capabilities, callbacks));
        result.put("syncLogs", syncLogs(orgId));
        result.put("audits", auditLogs(orgId));
        result.put("snapshots", snapshotViews(orgId));
        Map<String, Object> health = new LinkedHashMap<>();
        health.put("lastCheckAt", access.getLastCheckAt());
        health.put("lastError", safe(access.getLastError()));
        health.put("rateLimitSeconds", 30);
        result.put("health", health);
        Map<String, Object> permissions = new LinkedHashMap<>();
        permissions.put("canManage", Boolean.TRUE);
        permissions.put("canHighRisk", isHighRiskOperator());
        result.put("permissions", permissions);
        boolean needsWizard = !Boolean.TRUE.equals(entity.get("configured"))
                || capabilities.stream().noneMatch(c -> "OK".equals(c.get("status")) && !Boolean.FALSE.equals(c.get("enabled")));
        result.put("needsWizard", needsWizard);
        return result;
    }

    private Map<String, Object> providerInfo(Long orgId, boolean provider, WecomProviderAuth active, WecomAccessConfig access) {
        com.qiming.ai.entity.WecomProviderConfig pc = providerTokenService.config();
        boolean providerConfigured = pc != null && notBlank(pc.getSuiteId())
                && notBlank(providerTokenService.plainSecret(pc))
                && notBlank(providerTokenService.plainToken(pc))
                && notBlank(providerTokenService.plainAesKey(pc));
        boolean suiteTicketReady = pc != null && notBlank(pc.getSuiteTicket());
        WecomProviderAuth latest = active;
        if (latest == null) {
            latest = providerAuthMapper.selectOne(new LambdaQueryWrapper<WecomProviderAuth>()
                    .eq(WecomProviderAuth::getOrgId, orgId)
                    .orderByDesc(WecomProviderAuth::getId).last("limit 1"));
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("providerConfigured", providerConfigured);
        view.put("suiteTicketReady", suiteTicketReady);
        view.put("canOneClickAuth", providerConfigured && suiteTicketReady);
        view.put("currentMode", provider ? PROVIDER : SELF);
        view.put("providerAuthorized", active != null);
        view.put("authStatus", latest == null ? "NONE" : safe(latest.getStatus()));
        view.put("authorizedCorpId", latest == null ? "" : safe(latest.getAuthorizedCorpId()));
        view.put("authorizedCorpName", latest == null ? "" : safe(latest.getCorpName()));
        view.put("authorizedAt", latest == null ? null : latest.getAuthTime());
        view.put("corpTokenExpireAt", active == null ? null : active.getCorpTokenExpireAt());
        view.put("tokenValid", active != null && notBlank(safe(active.getCorpAccessToken()))
                && active.getCorpTokenExpireAt() != null && active.getCorpTokenExpireAt().isAfter(LocalDateTime.now()));
        view.put("enterpriseSidePending", latest != null && latest.getEnterpriseSidePending() != null
                && latest.getEnterpriseSidePending() == 1);
        view.put("lastError", latest == null ? "" : safe(latest.getLastError()));
        WecomConfigAudit lastFailure = auditMapper.selectOne(new LambdaQueryWrapper<WecomConfigAudit>()
                .eq(WecomConfigAudit::getOrgId, orgId)
                .eq(WecomConfigAudit::getAction, "PROVIDER_AUTH_FAILED")
                .orderByDesc(WecomConfigAudit::getId).last("limit 1"));
        view.put("lastAuthFailure", lastFailure == null ? "" : safe(lastFailure.getDetail()));
        view.put("lastAuthFailureAt", lastFailure == null ? null : lastFailure.getCreatedAt());
        view.put("platformConfigPath", "/pc/platform");
        return view;
    }

    private List<Map<String, Object>> providerCapabilityMatrix(boolean provider, WecomProviderAuth active,
                                                               List<Map<String, Object>> capabilities,
                                                               List<Map<String, Object>> callbacks,
                                                               Map<String, Object> providerInfo) {
        Map<String, Map<String, Object>> byCap = new LinkedHashMap<>();
        for (Map<String, Object> cap : capabilities) {
            byCap.put(String.valueOf(cap.get("capability")), cap);
        }
        Map<String, Map<String, Object>> cbByCap = new LinkedHashMap<>();
        for (Map<String, Object> cb : callbacks) {
            cbByCap.put(String.valueOf(cb.get("capability")), cb);
        }
        boolean authorized = active != null;
        String authStatus = String.valueOf(providerInfo.getOrDefault("authStatus", "NONE"));
        String pendingStatus = "REAUTH_REQUIRED".equals(authStatus) || "CANCELED".equals(authStatus)
                ? "REAUTH_REQUIRED" : "PENDING_AUTH";
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(providerMatrixRow("ADDRESS_BOOK", "通讯录与组织同步", "通讯录权限",
                "成员同步、部门树、岗位同步、自动同步", byCap.get(CAP_ADDRESS_BOOK), provider, authorized, pendingStatus));
        rows.add(providerMatrixRow("CUSTOMER_CONTACT", "客户联系与群发", "客户联系权限",
                "客户同步、渠道活码、欢迎语、群发", byCap.get(CAP_CUSTOMER_CONTACT), provider, authorized, pendingStatus));
        rows.add(providerMatrixRow("WECOM_KF", "微信客服会话", "微信客服权限",
                "客服账号、消息收发、AI 回复", byCap.get(CAP_WECOM_KF), provider, authorized, pendingStatus));
        rows.add(providerMatrixRow("CUSTOMER_INHERIT", "客户继承", "客户联系 + 客户继承权限",
                "离职继承、在职继承", byCap.get(CAP_CUSTOMER_CONTACT), provider, authorized, pendingStatus));
        rows.add(providerMatrixRow("ORG_AUTO_SYNC", "组织自动同步", "通讯录权限",
                "自动创建部门/员工、自动禁用离职员工", byCap.get(CAP_ADDRESS_BOOK), provider, authorized, pendingStatus));
        Map<String, Object> customerCb = cbByCap.get(CAP_CUSTOMER_CONTACT);
        String cbStatus = provider ? (authorized ? "OK" : pendingStatus)
                : (customerCb == null ? "NOT_CONFIGURED" : String.valueOf(customerCb.get("status")));
        rows.add(providerMatrixRow("CALLBACK", "回调事件", "回调/指令权限",
                "加好友回调、群发回执、授权变更回调", Map.of("status", cbStatus), provider, authorized, pendingStatus));
        return rows;
    }

    private Map<String, Object> providerMatrixRow(String capability, String label, String requiredScope,
                                                  String purpose, Map<String, Object> state,
                                                  boolean providerManaged, boolean authorized,
                                                  String pendingStatus) {
        String rawStatus = state == null ? "NOT_CONFIGURED" : safe(String.valueOf(state.get("status")));
        String stateError = state == null ? "" : safe(String.valueOf(state.get("lastError")));
        if (state != null && Boolean.FALSE.equals(state.get("enabled"))) {
            rawStatus = "DISABLED";
        }
        boolean covered;
        String status;
        String fixHint;
        if (providerManaged && !authorized) {
            status = pendingStatus;
            covered = false;
            fixHint = "点击一键授权或重新授权完成企业微信授权，并确认企业管理员同意权限";
        } else if ("OK".equals(rawStatus)) {
            status = "COVERED";
            covered = true;
            fixHint = "";
        } else if ("DISABLED".equals(rawStatus)) {
            status = "DISABLED";
            covered = false;
            fixHint = "能力已停用，可在能力配置中重新启用并测试";
        } else if ("NO_PERMISSION".equals(rawStatus) || "SCOPE_ERROR".equals(rawStatus)
                || "INVALID_SECRET".equals(rawStatus)) {
            status = "SCOPE_MISSING";
            covered = false;
            fixHint = notBlank(stateError) ? stateError
                    : "重新授权并勾选「" + requiredScope + "」，或联系企业管理员同意授权变更";
        } else if ("PENDING".equals(rawStatus) || "NOT_CONFIGURED".equals(rawStatus)) {
            status = "PENDING_TEST";
            covered = false;
            fixHint = "权限待检测，点击重新授权或立即巡检确认";
        } else {
            status = rawStatus;
            covered = false;
            fixHint = state == null ? "请先完成授权与检测" : stateError;
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("capability", capability);
        row.put("label", label);
        row.put("requiredScope", requiredScope);
        row.put("purpose", purpose);
        row.put("status", status);
        row.put("statusLabel", switch (status) {
            case "COVERED" -> "已覆盖";
            case "SCOPE_MISSING" -> "缺少授权";
            case "PENDING_AUTH" -> "未授权";
            case "REAUTH_REQUIRED" -> "需重新授权";
            case "PENDING_TEST" -> "待检测";
            case "DISABLED" -> "已停用";
            default -> statusLabel(status);
        });
        row.put("covered", covered);
        row.put("fixHint", fixHint);
        row.put("lastCheckAt", state == null ? null : state.get("lastCheckAt"));
        return row;
    }

    private Map<String, Object> organizationSummary(Long orgId) {
        Map<String, Object> org = new LinkedHashMap<>();
        long deptCount = wecomDepartmentMapper.selectCount(new LambdaQueryWrapper<WecomDepartment>()
                .eq(WecomDepartment::getOrgId, orgId));
        long mappedCount = wecomDepartmentMapper.selectCount(new LambdaQueryWrapper<WecomDepartment>()
                .eq(WecomDepartment::getOrgId, orgId).isNotNull(WecomDepartment::getCampusId));
        long staffBound = userMapper.selectCount(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId).eq(SysUser::getStatus, "ACTIVE")
                .isNotNull(SysUser::getWecomUserId).ne(SysUser::getWecomUserId, ""));
        SysOrgSyncConfig syncConfig = orgSyncConfigMapper.selectOne(new LambdaQueryWrapper<SysOrgSyncConfig>()
                .eq(SysOrgSyncConfig::getOrgId, orgId).last("limit 1"));
        SysOrgSyncLog lastLog = orgSyncLogMapper.selectOne(new LambdaQueryWrapper<SysOrgSyncLog>()
                .eq(SysOrgSyncLog::getOrgId, orgId).orderByDesc(SysOrgSyncLog::getId).last("limit 1"));
        List<WecomInheritBatch> batches = inheritBatchMapper.selectList(new LambdaQueryWrapper<WecomInheritBatch>()
                .eq(WecomInheritBatch::getOrgId, orgId).orderByDesc(WecomInheritBatch::getId).last("limit 3"));
        org.put("departmentCount", deptCount);
        org.put("mappedDepartmentCount", mappedCount);
        org.put("staffBoundCount", staffBound);
        org.put("autoCreateDepartment", syncConfig == null || syncConfig.getAutoCreateDepartment() == null || syncConfig.getAutoCreateDepartment() == 1);
        org.put("autoCreateStaff", syncConfig != null && syncConfig.getAutoCreateStaff() != null && syncConfig.getAutoCreateStaff() == 1);
        org.put("autoDisableOnLeave", syncConfig == null || syncConfig.getAutoDisableOnLeave() == null || syncConfig.getAutoDisableOnLeave() == 1);
        org.put("autoSyncPosition", syncConfig != null && syncConfig.getAutoSyncPosition() != null && syncConfig.getAutoSyncPosition() == 1);
        org.put("lastSyncAt", lastLog == null ? null : lastLog.getCreatedAt());
        org.put("lastSyncSummary", lastLog == null ? "" : safe(lastLog.getSummary()));
        org.put("lastSyncType", lastLog == null ? "" : safe(lastLog.getSyncType()));
        org.put("inheritBatchCount", batches.size());
        List<Map<String, Object>> inheritViews = new ArrayList<>();
        for (WecomInheritBatch batch : batches) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", batch.getId());
            row.put("inheritType", batch.getInheritType());
            row.put("inheritTypeLabel", "ON_JOB".equalsIgnoreCase(batch.getInheritType()) ? "在职继承" : "离职继承");
            row.put("handoverName", safe(batch.getHandoverName()));
            row.put("takeoverName", safe(batch.getTakeoverName()));
            row.put("status", safe(batch.getStatus()));
            row.put("customerTotal", batch.getCustomerTotal());
            row.put("customerSuccess", batch.getCustomerSuccess());
            row.put("customerWaiting", batch.getCustomerWaiting());
            row.put("customerFailed", batch.getCustomerFailed());
            row.put("groupTotal", batch.getGroupTotal());
            row.put("createdAt", batch.getCreatedAt());
            inheritViews.add(row);
        }
        org.put("recentInherits", inheritViews);
        return org;
    }

    private Map<String, Object> addressBookView(Long orgId, WecomConfig wc, WecomCustomerConfig cc,
                                               boolean provider, WecomProviderAuth auth, String corpId) {
        WecomCapabilityState state = state(orgId, CAP_ADDRESS_BOOK);
        String secret = addressBookSecret(wc);
        boolean configured = provider ? auth != null : (notBlank(corpId) && notBlank(secret));
        boolean enabled = state == null || state.getEnabled() == null || state.getEnabled() == 1;
        if (!enabled) {
            configured = configured && true;
        }
        String status = state != null && notBlank(state.getStatus()) && !"NOT_CONFIGURED".equals(state.getStatus())
                ? state.getStatus() : (configured ? "PENDING" : "NOT_CONFIGURED");
        if (!enabled) {
            status = "DISABLED";
        }
        Map<String, Object> view = baseCapabilityView(CAP_ADDRESS_BOOK, "通讯录与员工同步",
                "读取企业微信通讯录成员，用于员工绑定、部门与校区同步",
                configured, enabled, status, state, provider);
        view.put("appSecretMasked", mask(secret));
        view.put("secretMasked", mask(secret));
        view.put("credentialType", provider ? "PROVIDER_AUTH" : (notBlank(safe(wc == null ? null : wc.getAppSecret()))
                ? "APP_SECRET" : "WECOM_SECRET"));
        view.put("impact", "异常时无法同步企微组织、成员绑定和部门校区");
        view.put("fixHint", "填写具备通讯录权限的企业应用 Secret，并确认应用可见范围");
        return view;
    }

    private Map<String, Object> customerContactView(Long orgId, WecomConfig wc, WecomCustomerConfig cc,
                                                    boolean provider, WecomProviderAuth auth, String corpId) {
        WecomCapabilityState state = state(orgId, CAP_CUSTOMER_CONTACT);
        boolean unified = state != null && "UNIFIED".equalsIgnoreCase(safe(state.getSecretMode()));
        if (!unified && state == null && wc != null && cc != null
                && notBlank(safe(wc.getAppSecret())) && safe(wc.getAppSecret()).equals(safe(cc.getContactSecret()))) {
            unified = true;
        }
        String secret = customerSecret(wc, cc, unified);
        boolean configured = provider ? auth != null : (notBlank(corpId) && notBlank(secret));
        boolean enabled = state != null && state.getEnabled() != null
                ? state.getEnabled() == 1 : (cc == null || cc.getEnabled() == null || cc.getEnabled() == 1);
        String status = state != null && notBlank(state.getStatus()) && !"NOT_CONFIGURED".equals(state.getStatus())
                ? state.getStatus() : fallbackCustomerStatus(cc, configured);
        if (!enabled) {
            status = "DISABLED";
        }
        Map<String, Object> view = baseCapabilityView(CAP_CUSTOMER_CONTACT, "客户联系与群发",
                "渠道活码加好友、客户同步、自动欢迎语与企业群发",
                configured, enabled, status, state, provider);
        view.put("contactSecretMasked", mask(notBlank(secret) && !unified ? secret : (cc == null ? "" : safe(cc.getContactSecret()))));
        view.put("secretMasked", mask(secret));
        view.put("secretMode", unified ? "UNIFIED" : "SEPARATE");
        view.put("useAddressBookSecret", unified);
        view.put("appSecretAvailable", wc != null && notBlank(safe(wc.getAppSecret())));
        view.put("permissionStatus", cc == null ? "" : safe(cc.getPermissionStatus()));
        view.put("scopeStatus", cc == null ? "" : safe(cc.getScopeStatus()));
        view.put("contactCount", orgId == null ? 0 : contactMapper.selectCount(new LambdaQueryWrapper<WecomCustomerContact>()
                .eq(WecomCustomerContact::getOrgId, orgId).eq(WecomCustomerContact::getStatus, "ACTIVE")));
        view.put("impact", "异常时无法同步客户、创建渠道活码、发送欢迎语或群发");
        view.put("fixHint", "填写客户联系 Secret，或在通讯录应用 Secret 已验证具备客户联系可调用权限时选择统一 Secret");
        return view;
    }

    private Map<String, Object> wecomKfView(Long orgId, WecomConfig wc, boolean provider,
                                            WecomProviderAuth auth, String corpId) {
        WecomCapabilityState state = state(orgId, CAP_WECOM_KF);
        String secret = kfSecret(wc);
        boolean configured = provider ? auth != null
                : (notBlank(corpId) && notBlank(secret) && wc != null && notBlank(wc.getOpenKfId()));
        boolean enabled = state == null || state.getEnabled() == null || state.getEnabled() == 1;
        String status = state != null && notBlank(state.getStatus()) && !"NOT_CONFIGURED".equals(state.getStatus())
                ? state.getStatus() : (configured ? "PENDING" : "NOT_CONFIGURED");
        if (!enabled) {
            status = "DISABLED";
        }
        Map<String, Object> view = baseCapabilityView(CAP_WECOM_KF, "微信客服会话",
                "读取微信客服账号、接待人员与家长消息",
                configured, enabled, status, state, provider);
        view.put("secretMasked", mask(secret));
        view.put("kfSecretMasked", mask(secret));
        view.put("openKfId", wc == null ? "" : safe(wc.getOpenKfId()));
        view.put("mode", wc == null ? "WECOM" : wecomService.mode(wc));
        view.put("impact", "异常时无法同步客服账号与家长微信消息");
        view.put("fixHint", "填写微信客服 Secret 并选择默认客服账号");
        return view;
    }

    private Map<String, Object> baseCapabilityView(String capability, String label, String description,
                                                    boolean configured, boolean enabled, String status,
                                                    WecomCapabilityState state, boolean provider) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("capability", capability);
        view.put("label", label);
        view.put("description", description);
        view.put("configured", configured);
        view.put("enabled", enabled);
        view.put("status", status);
        view.put("statusLabel", statusLabel(status));
        view.put("lastCheckAt", state == null ? null : state.getLastCheckAt());
        view.put("lastSyncAt", state == null ? null : state.getLastSyncAt());
        view.put("lastError", state == null ? "" : safe(state.getLastError()));
        view.put("lastMessage", state == null ? "" : safe(state.getLastMessage()));
        view.put("providerManaged", provider);
        view.put("canEditSecret", !provider);
        view.put("canToggle", true);
        return view;
    }

    private String fallbackCustomerStatus(WecomCustomerConfig cc, boolean configured) {
        if (!configured) {
            return "NOT_CONFIGURED";
        }
        if (cc == null) {
            return "PENDING";
        }
        String permission = safe(cc.getPermissionStatus()).toUpperCase(Locale.ROOT);
        String scope = safe(cc.getScopeStatus()).toUpperCase(Locale.ROOT);
        if ("OK".equals(permission) && ("EMPTY".equals(scope) || "NO_SCOPE".equals(scope))) {
            return "SCOPE_ERROR";
        }
        if ("OK".equals(permission) && "OK".equals(scope)) {
            return "OK";
        }
        if ("NO_PERMISSION".equals(permission)) {
            return "NO_PERMISSION";
        }
        if ("ERROR".equals(permission)) {
            return "CHECK_FAILED";
        }
        if ("PENDING".equals(permission)) {
            return "PENDING";
        }
        return "PENDING";
    }

    private Map<String, Object> callbackView(Long orgId, String capability, boolean provider,
                                             WecomProviderAuth auth, WecomConfig wc, WecomCustomerConfig cc) {
        WecomCallbackState state = callbackState(orgId, capability);
        boolean customer = CAP_CUSTOMER_CONTACT.equals(capability);
        String scope = provider ? "SUITE" : "ORG";
        boolean configured;
        String activeToken;
        String activeAes;
        if (provider) {
            configured = auth != null;
            activeToken = "";
            activeAes = "";
        } else if (customer) {
            activeToken = cc == null ? "" : safe(cc.getToken());
            activeAes = cc == null ? "" : safe(cc.getEncodingAesKey());
            configured = notBlank(activeToken) && notBlank(activeAes);
        } else {
            activeToken = wc == null ? "" : safe(wc.getToken());
            activeAes = wc == null ? "" : safe(wc.getEncodingAesKey());
            configured = notBlank(activeToken) && notBlank(activeAes);
        }
        String status;
        if (provider) {
            status = configured ? "OK" : "PENDING";
        } else if (state != null && notBlank(state.getStatus()) && !"NOT_CONFIGURED".equals(state.getStatus())) {
            status = state.getStatus();
        } else {
            status = configured ? "OK" : "NOT_CONFIGURED";
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("capability", capability);
        view.put("label", customer ? "客户联系回调" : "微信客服 / 应用回调");
        view.put("scope", scope);
        view.put("providerManaged", provider);
        view.put("canEdit", !provider && !"DISCONNECTED".equals(safe(access(orgId).getStatus())));
        view.put("callbackUrl", customer ? customerCallbackUrl(orgId, provider) : appCallbackUrl());
        view.put("token", activeToken);
        view.put("encodingAesKeyMasked", mask(activeAes));
        view.put("hasAesKey", notBlank(activeAes));
        view.put("pendingToken", state == null ? "" : safe(state.getPendingToken()));
        view.put("pendingAesKey", state == null ? "" : safe(state.getPendingAesKey()));
        view.put("hasPending", state != null && notBlank(state.getPendingToken()));
        boolean pendingVerified = state != null && state.getPendingVerified() != null && state.getPendingVerified() == 1;
        view.put("pendingVerified", pendingVerified);
        view.put("canActivate", pendingVerified && notBlank(state == null ? "" : state.getPendingToken()));
        view.put("status", status);
        view.put("statusLabel", statusLabel(status));
        view.put("lastEventAt", lastEventAt(orgId, customer));
        view.put("lastTestAt", state == null ? null : state.getLastTestAt());
        view.put("lastError", state == null ? "" : safe(state.getLastError()));
        view.put("note", provider ? "服务商模式下回调由服务商 suite 统一配置，机构不可修改"
                : "自营机构级回调：可自动生成候选密钥，填入企微后台验证后再激活");
        return view;
    }

    private WecomAccessConfig access(Long orgId) {
        return accessMapper.selectOne(new LambdaQueryWrapper<WecomAccessConfig>()
                .eq(WecomAccessConfig::getOrgId, orgId).last("limit 1"));
    }

    private WecomCapabilityState state(Long orgId, String capability) {
        return capabilityMapper.selectOne(new LambdaQueryWrapper<WecomCapabilityState>()
                .eq(WecomCapabilityState::getOrgId, orgId)
                .eq(WecomCapabilityState::getCapability, capability).last("limit 1"));
    }

    private WecomCallbackState callbackState(Long orgId, String capability) {
        return callbackMapper.selectOne(new LambdaQueryWrapper<WecomCallbackState>()
                .eq(WecomCallbackState::getOrgId, orgId)
                .eq(WecomCallbackState::getCapability, capability).last("limit 1"));
    }

    private LocalDateTime lastEventAt(Long orgId, boolean customer) {
        try {
            if (customer) {
                List<WecomCustomerEvent> events = eventMapper.selectList(new LambdaQueryWrapper<WecomCustomerEvent>()
                        .eq(WecomCustomerEvent::getOrgId, orgId)
                        .orderByDesc(WecomCustomerEvent::getId).last("limit 1"));
                return events.isEmpty() ? null : events.get(0).getCreatedAt();
            }
        } catch (Exception ignored) {
            // 查询失败不阻塞概览
        }
        return null;
    }

    private List<Map<String, Object>> issues(Long orgId, WecomConfig wc, WecomCustomerConfig cc, boolean provider,
                                             WecomProviderAuth auth, String corpId,
                                             List<Map<String, Object>> capabilities,
                                             List<Map<String, Object>> callbacks) {
        List<Map<String, Object>> list = new ArrayList<>();
        WecomAccessConfig access = access(orgId);
        if (access != null && "DISCONNECTED".equalsIgnoreCase(safe(access.getStatus()))) {
            list.add(issue("DISCONNECTED", "WARN", "当前机构已解除企业微信接入",
                    "同步、回调和群发能力不可用，历史数据仍保留", "完成重新接入后可恢复", "entity"));
        }
        if (!provider && wc != null && cc != null
                && notBlank(wc.getCorpId()) && notBlank(cc.getCorpId())
                && !wc.getCorpId().trim().equalsIgnoreCase(cc.getCorpId().trim())) {
            list.add(issue("CORP_MISMATCH", "ERROR", "员工同步与客户联系使用的 CorpID 不一致",
                    "员工绑定可能无法用于客户联系、渠道活码或群发",
                    "前往企业微信接入统一企业主体，或检查两边配置", "entity"));
        }
        if (provider && auth == null) {
            list.add(issue("PROVIDER_UNAUTHORIZED", "ERROR", "服务商尚未授权当前机构",
                    "所有企微能力不可用", "点击重新授权完成服务商扫码授权", "entity"));
        }
        for (Map<String, Object> cap : capabilities) {
            if (Boolean.FALSE.equals(cap.get("enabled"))) {
                list.add(issue("CAP_DISABLED_" + cap.get("capability"), "INFO",
                        cap.get("label") + "已停用", String.valueOf(cap.get("impact")),
                        "重新启用并测试后恢复", cap.get("capability")));
                continue;
            }
            String status = String.valueOf(cap.get("status"));
            if (!"OK".equals(status)) {
                String level = "NOT_CONFIGURED".equals(status) || "PENDING".equals(status) ? "WARN" : "ERROR";
                String title = !cap.get("configured").equals(true) ? cap.get("label") + "未配置"
                        : cap.get("label") + "状态异常：" + cap.get("statusLabel");
                list.add(issue("CAP_" + cap.get("capability") + "_" + status, level, title,
                        String.valueOf(cap.get("impact")),
                        notBlank(String.valueOf(cap.get("lastError"))) ? String.valueOf(cap.get("lastError")) : String.valueOf(cap.get("fixHint")),
                        cap.get("capability")));
            }
        }
        for (Map<String, Object> cb : callbacks) {
            if (Boolean.TRUE.equals(cb.get("hasPending"))) {
                list.add(issue("CALLBACK_PENDING_" + cb.get("capability"), "WARN", cb.get("label") + "回调密钥待激活",
                        "候选密钥尚未切换为生效密钥", "把候选 Token / EncodingAESKey 填入企微后台后点击「验证并激活」",
                        cb.get("capability")));
            }
        }
        return list;
    }

    private Map<String, Object> issue(String code, String level, String title, String impact, String fix, Object target) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("code", code);
        row.put("level", level);
        row.put("title", title);
        row.put("impact", impact);
        row.put("fix", fix);
        row.put("target", target);
        return row;
    }

    // ==================== 保存主体 / 能力 ====================

    public Map<String, Object> saveEntity(Long orgId, Map<String, Object> body) {
        WecomAccessConfig access = ensureAccessConfig(orgId);
        assertVersion(access, body);
        WecomConfig wc = wecomService.config(orgId);
        WecomCustomerConfig cc = customerConfig(orgId);
        boolean provider = isProvider(orgId, wc, access);
        if (provider) {
            throw new BizException("当前为服务商代管模式，企业主体由服务商授权确定，不能手工修改");
        }
        String currentCorp = effectiveCorpId(orgId, access, wc, cc, false, null);
        String corpId = text(body == null ? null : body.get("corpId"));
        if (notBlank(corpId) && notBlank(currentCorp) && !corpId.equalsIgnoreCase(currentCorp)) {
            throw new BizException("修改企业主体请使用「更换企业主体」流程，不能直接覆盖 CorpID");
        }
        if (notBlank(corpId)) {
            assertCorpIdUnique(orgId, corpId);
            architectCorpId(orgId, access, wc, cc, corpId);
        } else if (notBlank(currentCorp)) {
            access.setCorpId(currentCorp);
        } else {
            throw new BizException("请填写企业ID（CorpID）");
        }
        if (body != null && body.containsKey("corpName")) {
            String name = text(body.get("corpName"));
            if (name.length() > 120) {
                throw new BizException("企业名称最多 120 个字符");
            }
            access.setCorpName(name);
        }
        access.setUpdatedAt(LocalDateTime.now());
        access.setVersion((access.getVersion() == null ? 1 : access.getVersion()) + 1);
        accessMapper.updateById(access);
        audit(orgId, "SAVE_ENTITY", "保存企业主体：" + safe(access.getCorpId()), text(body == null ? null : body.get("reason")));
        return overview(orgId);
    }

    private void assertVersion(WecomAccessConfig access, Map<String, Object> body) {
        if (access == null || body == null || body.get("version") == null
                || String.valueOf(body.get("version")).isBlank()) {
            return;
        }
        int expected;
        try {
            expected = Integer.parseInt(String.valueOf(body.get("version")).trim());
        } catch (NumberFormatException e) {
            return;
        }
        int current = access.getVersion() == null ? 1 : access.getVersion();
        if (expected != current) {
            throw new BizException(409, "配置已被他人修改（当前版本 v" + current
                    + "，提交版本 v" + expected + "），请刷新后重试");
        }
    }

    private void architectCorpId(Long orgId, WecomAccessConfig access, WecomConfig wc, WecomCustomerConfig cc, String corpId) {
        access.setCorpId(corpId);
        if (wc != null) {
            wc.setCorpId(corpId);
            wecomConfigMapper.updateById(wc);
        }
        if (cc != null) {
            cc.setCorpId(corpId);
            customerConfigMapper.updateById(cc);
        }
    }

    public Map<String, Object> saveCapability(Long orgId, String capability, Map<String, Object> body) {
        String cap = normalizeCapability(capability);
        Map<String, Object> payload = body == null ? Map.of() : body;
        WecomAccessConfig access = ensureAccessConfig(orgId);
        assertVersion(access, payload);
        WecomConfig wc = wecomService.config(orgId);
        WecomCustomerConfig cc = customerConfig(orgId);
        boolean provider = isProvider(orgId, wc, access);
        String corpId = effectiveCorpId(orgId, access, wc, cc, provider,
                provider ? providerTokenService.activeAuthByOrg(orgId) : null);
        boolean enabled = payload.get("enabled") == null || flag(payload.get("enabled"));

        if (CAP_ADDRESS_BOOK.equals(cap)) {
            String candidate = firstText(payload.get("appSecret"), payload.get("secret"));
            if (!provider) {
                if (!notBlank(candidate)) {
                    candidate = addressBookSecret(wc);
                }
                if (!notBlank(candidate)) {
                    throw new BizException("请填写具备通讯录权限的企业应用 Secret");
                }
                if (!notBlank(corpId)) {
                    throw new BizException("请先保存企业主体 CorpID");
                }
                CheckResult check = checkAddressBook(false, orgId, corpId, candidate);
                if (!check.ok()) {
                    throw new BizException("通讯录 Secret 预检未通过：" + check.message());
                }
                Map<String, Object> save = new LinkedHashMap<>();
                if (notBlank(firstText(payload.get("appSecret"), payload.get("secret")))) {
                    save.put("appSecret", candidate);
                }
                if (wc == null || !notBlank(wc.getCorpId())) {
                    save.put("corpId", corpId);
                }
                if (!save.isEmpty()) {
                    wecomService.saveConfig(orgId, save);
                }
                // 统一 Secret 模式：通讯录 Secret 变更同步给客户联系并标记待测试
                WecomCapabilityState customerState = state(orgId, CAP_CUSTOMER_CONTACT);
                if (customerState != null && "UNIFIED".equalsIgnoreCase(safe(customerState.getSecretMode()))) {
                    WecomCustomerConfig latest = customerConfig(orgId);
                    if (latest != null) {
                        latest.setContactSecret(candidate);
                        latest.setUpdatedAt(LocalDateTime.now());
                        customerConfigMapper.updateById(latest);
                    }
                    customerState.setStatus("PENDING");
                    customerState.setLastError("通讯录应用 Secret 已变更，请重新测试客户联系");
                    customerState.setUpdatedAt(LocalDateTime.now());
                    capabilityMapper.updateById(customerState);
                }
                upsertState(orgId, cap, enabled ? "OK" : "DISABLED", enabled,
                        state(orgId, cap) == null ? null : state(orgId, cap).getSecretMode(), "");
            } else {
                upsertState(orgId, cap, enabled ? "OK" : "DISABLED", enabled, null, "");
            }
            audit(orgId, "SAVE_CAPABILITY", "保存通讯录配置（" + (enabled ? "启用" : "停用") + "）",
                    payload.get("reason") == null ? "" : String.valueOf(payload.get("reason")));
            bumpAccessVersion(orgId);
            return overview(orgId);
        }

        if (CAP_CUSTOMER_CONTACT.equals(cap)) {
            boolean useAddressSecret = flag(payload.get("useAddressBookSecret"))
                    || "UNIFIED".equalsIgnoreCase(text(payload.get("secretMode")));
            String candidate = firstText(payload.get("contactSecret"), payload.get("secret"));
            if (useAddressSecret && !provider) {
                candidate = wc == null ? "" : safe(wc.getAppSecret());
                if (!notBlank(candidate)) {
                    throw new BizException("通讯录尚未配置应用 Secret，无法使用统一 Secret 模式");
                }
            }
            if (!provider) {
                if (!notBlank(candidate)) {
                    candidate = cc == null ? "" : safe(cc.getContactSecret());
                }
                if (!notBlank(candidate)) {
                    throw new BizException("请填写客户联系 Secret，或先配置通讯录应用 Secret 并选择统一 Secret");
                }
                CheckResult check = checkCustomerContact(false, orgId, corpId, candidate);
                if (!check.ok()) {
                    throw new BizException("客户联系 Secret 预检未通过：" + check.message());
                }
                Map<String, Object> save = new LinkedHashMap<>();
                if (notBlank(corpId)) {
                    save.put("corpId", corpId);
                }
                save.put("contactSecret", candidate);
                save.put("enabled", enabled ? 1 : 0);
                customerService.saveConfig(orgId, save);
                upsertState(orgId, cap, enabled ? "OK" : "DISABLED", enabled,
                        useAddressSecret ? "UNIFIED" : "SEPARATE", "");
            } else {
                customerService.saveConfig(orgId, Map.of("enabled", enabled ? 1 : 0));
                upsertState(orgId, cap, enabled ? "OK" : "DISABLED", enabled, "SEPARATE", "");
            }
            audit(orgId, "SAVE_CAPABILITY", "保存客户联系配置（" + (enabled ? "启用" : "停用")
                    + (useAddressSecret ? "，统一 Secret" : "，独立 Secret") + "）",
                    payload.get("reason") == null ? "" : String.valueOf(payload.get("reason")));
            bumpAccessVersion(orgId);
            return overview(orgId);
        }

        if (CAP_WECOM_KF.equals(cap)) {
            String candidate = firstText(payload.get("secret"), payload.get("kfSecret"));
            String openKfId = text(payload.get("openKfId"));
            if (!provider) {
                if (!notBlank(candidate)) {
                    candidate = kfSecret(wc);
                }
                if (!notBlank(candidate)) {
                    throw new BizException("请填写微信客服 Secret");
                }
                if (!notBlank(corpId)) {
                    throw new BizException("请先保存企业主体 CorpID");
                }
                CheckResult check = checkWecomKf(false, orgId, corpId, candidate, openKfId);
                if (!check.ok()) {
                    throw new BizException("微信客服 Secret 预检未通过：" + check.message());
                }
                Map<String, Object> save = new LinkedHashMap<>();
                if (notBlank(firstText(payload.get("secret"), payload.get("kfSecret")))) {
                    save.put("secret", candidate);
                }
                if (notBlank(openKfId)) {
                    save.put("openKfId", openKfId);
                }
                if (wc == null || !notBlank(wc.getCorpId())) {
                    save.put("corpId", corpId);
                }
                if (!save.isEmpty()) {
                    wecomService.saveConfig(orgId, save);
                }
                upsertState(orgId, cap, enabled ? "OK" : "DISABLED", enabled, null, "");
            } else {
                upsertState(orgId, cap, enabled ? "OK" : "DISABLED", enabled, null, "");
            }
            audit(orgId, "SAVE_CAPABILITY", "保存微信客服配置（" + (enabled ? "启用" : "停用") + "）",
                    payload.get("reason") == null ? "" : String.valueOf(payload.get("reason")));
            bumpAccessVersion(orgId);
            return overview(orgId);
        }
        throw new BizException("不支持的能力类型：" + capability);
    }

    public boolean isCapabilityEnabled(Long orgId, String capability) {
        WecomCapabilityState state = state(orgId, normalizeCapability(capability));
        return state == null || state.getEnabled() == null || state.getEnabled() == 1;
    }

    public void assertCapabilityUsable(Long orgId, String capability) {
        WecomCapabilityState state = state(orgId, normalizeCapability(capability));
        if (state == null) {
            return;
        }
        if (state.getEnabled() != null && state.getEnabled() == 0) {
            throw new BizException(409, "该能力已停用，请先前往「企业微信接入」启用并测试");
        }
        String status = safe(state.getStatus()).toUpperCase(Locale.ROOT);
        if (List.of("NO_PERMISSION", "INVALID_SECRET", "SCOPE_ERROR", "REAUTH_REQUIRED", "PENDING_AUTH").contains(status)) {
            String message = notBlank(state.getLastError()) ? state.getLastError() : "请先在「企业微信接入」完成授权或检测";
            throw new BizException(409, "当前能力不可用：" + message);
        }
    }

    public void markCapabilitySynced(Long orgId, String capability) {
        WecomCapabilityState st = state(orgId, normalizeCapability(capability));
        if (st != null) {
            st.setLastSyncAt(LocalDateTime.now());
            st.setUpdatedAt(LocalDateTime.now());
            capabilityMapper.updateById(st);
        }
    }

    public void recordAudit(Long orgId, String action, String detail, String reason) {
        audit(orgId, action, detail, reason);
    }

    /**
     * 服务商授权成功 / 变更 / 取消 / 切换模式后自动重算各能力状态与授权矩阵。
     */
    public void recalculateProviderCapabilities(Long orgId, String reason, boolean runTests) {
        if (orgId == null) {
            return;
        }
        try {
            WecomAccessConfig access = ensureAccessConfig(orgId);
            WecomProviderAuth active = providerTokenService.activeAuthByOrg(orgId);
            WecomProviderAuth latest = active != null ? active : providerAuthMapper.selectOne(
                    new LambdaQueryWrapper<WecomProviderAuth>()
                            .eq(WecomProviderAuth::getOrgId, orgId)
                            .orderByDesc(WecomProviderAuth::getId).last("limit 1"));
            LocalDateTime now = LocalDateTime.now();
            WecomConfig wc = wecomService.config(orgId);
            WecomCustomerConfig cc = customerConfig(orgId);
            if (!isProvider(orgId, wc, access)) {
                // 已切回自营：按自营凭据重新检测能力，不能继续沿用「服务商未授权」状态
                String corpId = effectiveCorpId(orgId, access, wc, cc, false, null);
                String openKfId = wc == null ? "" : safe(wc.getOpenKfId());
                List<String> errors = new ArrayList<>();
                for (String cap : CAPABILITIES) {
                    WecomCapabilityState existing = state(orgId, cap);
                    boolean enabled = existing == null || existing.getEnabled() == null || existing.getEnabled() == 1;
                    if (!enabled) {
                        upsertState(orgId, cap, "DISABLED", false,
                                existing == null ? null : existing.getSecretMode(), "已停用");
                        continue;
                    }
                    String secret = "";
                    if (CAP_ADDRESS_BOOK.equals(cap)) {
                        secret = addressBookSecret(wc);
                    } else if (CAP_CUSTOMER_CONTACT.equals(cap)) {
                        boolean unified = existing != null && "UNIFIED".equalsIgnoreCase(safe(existing.getSecretMode()));
                        secret = customerSecret(wc, cc, unified);
                    } else if (CAP_WECOM_KF.equals(cap)) {
                        secret = kfSecret(wc);
                    }
                    CheckResult result = checkCapability(cap, false, orgId, corpId, secret, openKfId);
                    upsertState(orgId, cap, result.status(), true,
                            existing == null ? null : existing.getSecretMode(), result.message());
                    if (!result.ok()) {
                        errors.add(cap + "：" + result.message());
                    }
                }
                access.setAccessMode(SELF);
                if (notBlank(corpId)) {
                    access.setCorpId(corpId);
                }
                access.setStatus("ACTIVE");
                access.setLastCheckAt(now);
                access.setLastError(errors.isEmpty() ? "" : truncate(String.join("；", errors), 500));
                access.setUpdatedAt(now);
                accessMapper.updateById(access);
                audit(orgId, "PROVIDER_AUTH_RECALC", reason + "：已切回自营模式，按自营凭据重算能力"
                        + (errors.isEmpty() ? "，全部正常" : "，异常 " + errors.size() + " 项"), "");
                return;
            }
            if (active == null) {
                String status = latest != null && List.of("REAUTH_REQUIRED", "CANCELED", "DISABLED")
                        .contains(safe(latest.getStatus()).toUpperCase(Locale.ROOT)) ? "REAUTH_REQUIRED" : "PENDING";
                String message = latest != null && notBlank(latest.getLastError()) ? latest.getLastError()
                        : "服务商尚未授权或授权已失效，请完成一键授权";
                for (String cap : CAPABILITIES) {
                    WecomCapabilityState existing = state(orgId, cap);
                    boolean enabled = existing == null || existing.getEnabled() == null || existing.getEnabled() == 1;
                    upsertState(orgId, cap, enabled ? status : "DISABLED", enabled,
                            existing == null ? null : existing.getSecretMode(), message);
                }
                access.setAccessMode(SELF);
                access.setLastCheckAt(now);
                access.setLastError(message);
                access.setUpdatedAt(now);
                accessMapper.updateById(access);
                audit(orgId, "PROVIDER_AUTH_RECALC", reason + "：未检测到有效服务商授权，能力状态已更新为待授权", "");
                return;
            }
            String openKfId = wc == null ? "" : safe(wc.getOpenKfId());
            List<String> errors = new ArrayList<>();
            for (String cap : CAPABILITIES) {
                WecomCapabilityState existing = state(orgId, cap);
                boolean enabled = existing == null || existing.getEnabled() == null || existing.getEnabled() == 1;
                if (!enabled) {
                    upsertState(orgId, cap, "DISABLED", false,
                            existing == null ? null : existing.getSecretMode(), "已停用");
                    continue;
                }
                if (runTests) {
                    CheckResult result = checkCapability(cap, true, orgId, "", "", openKfId);
                    upsertState(orgId, cap, result.status(), true,
                            existing == null ? null : existing.getSecretMode(), result.message());
                    if (!result.ok()) {
                        errors.add(cap + "：" + result.message());
                    }
                } else {
                    upsertState(orgId, cap, "PENDING", true,
                            existing == null ? null : existing.getSecretMode(), "授权已更新，请测试");
                }
            }
            access.setAccessMode(PROVIDER);
            access.setCorpId(safe(active.getAuthorizedCorpId()));
            access.setStatus("ACTIVE");
            access.setLastCheckAt(now);
            access.setLastError(errors.isEmpty() ? "" : truncate(String.join("；", errors), 500));
            access.setUpdatedAt(now);
            accessMapper.updateById(access);
            audit(orgId, "PROVIDER_AUTH_RECALC", reason + "：已自动重算服务商能力状态"
                    + (errors.isEmpty() ? "，全部正常" : "，异常 " + errors.size() + " 项"), "");
        } catch (Exception e) {
            log.warn("recalculate provider capabilities failed org={}: {}", orgId, e.getMessage());
        }
    }

    private void bumpAccessVersion(Long orgId) {
        WecomAccessConfig access = access(orgId);
        if (access != null) {
            access.setVersion((access.getVersion() == null ? 1 : access.getVersion()) + 1);
            access.setUpdatedAt(LocalDateTime.now());
            accessMapper.updateById(access);
        }
    }

    private void upsertState(Long orgId, String capability, String status, boolean enabled, String secretMode, String message) {
        WecomCapabilityState existing = state(orgId, capability);
        LocalDateTime now = LocalDateTime.now();
        // 成功/中性状态（如「接口连通正常，共 6 个客服账号」）写入 lastMessage，仅异常状态写入 lastError，避免前端把正常提示渲染成红色错误
        boolean errorStatus = List.of("INVALID_SECRET", "NO_PERMISSION", "SCOPE_ERROR", "CALLBACK_ERROR",
                "CHECK_FAILED", "UNREACHABLE", "REAUTH_REQUIRED", "PENDING_AUTH")
                .contains(safe(status).toUpperCase(Locale.ROOT));
        String lastError = errorStatus ? (message == null ? "" : message) : "";
        String lastMessage = errorStatus ? "" : (message == null ? "" : message);
        if (existing == null) {
            existing = new WecomCapabilityState();
            existing.setOrgId(orgId);
            existing.setCapability(capability);
            existing.setEnabled(enabled ? 1 : 0);
            existing.setStatus(status);
            existing.setSecretMode(secretMode);
            existing.setLastCheckAt(now);
            existing.setLastError(lastError);
            existing.setLastMessage(lastMessage);
            existing.setUpdatedAt(now);
            capabilityMapper.insert(existing);
        } else {
            existing.setStatus(status);
            existing.setEnabled(enabled ? 1 : 0);
            if (notBlank(secretMode)) {
                existing.setSecretMode(secretMode);
            }
            existing.setLastCheckAt(now);
            existing.setLastError(lastError);
            existing.setLastMessage(lastMessage);
            existing.setUpdatedAt(now);
            capabilityMapper.updateById(existing);
        }
    }

    // ==================== 预检 / 测试 / 巡检 ====================

    public Map<String, Object> preflightCapability(Long orgId, String capability, Map<String, Object> body) {
        String cap = normalizeCapability(capability);
        Map<String, Object> payload = body == null ? Map.of() : body;
        WecomAccessConfig access = ensureAccessConfig(orgId);
        WecomConfig wc = wecomService.config(orgId);
        WecomCustomerConfig cc = customerConfig(orgId);
        boolean provider = isProvider(orgId, wc, access);
        String corpId = text(payload.get("corpId"));
        if (!notBlank(corpId)) {
            corpId = effectiveCorpId(orgId, access, wc, cc, provider,
                    provider ? providerTokenService.activeAuthByOrg(orgId) : null);
        }
        CheckResult result;
        if (provider) {
            result = checkCapability(cap, true, orgId, corpId, "", text(payload.get("openKfId")));
        } else if (CAP_ADDRESS_BOOK.equals(cap)) {
            String secret = firstText(payload.get("appSecret"), payload.get("secret"));
            if (!notBlank(secret)) {
                secret = addressBookSecret(wc);
            }
            result = checkAddressBook(false, orgId, corpId, secret);
        } else if (CAP_CUSTOMER_CONTACT.equals(cap)) {
            boolean useAB = flag(payload.get("useAddressBookSecret"))
                    || "UNIFIED".equalsIgnoreCase(text(payload.get("secretMode")));
            String secret = firstText(payload.get("contactSecret"), payload.get("secret"));
            if (useAB) {
                secret = firstText(payload.get("appSecret"), wc == null ? "" : safe(wc.getAppSecret()));
            }
            if (!notBlank(secret) && cc != null) {
                secret = safe(cc.getContactSecret());
            }
            result = checkCustomerContact(false, orgId, corpId, secret);
        } else {
            String secret = firstText(payload.get("secret"), payload.get("kfSecret"));
            if (!notBlank(secret)) {
                secret = kfSecret(wc);
            }
            result = checkWecomKf(false, orgId, corpId, secret,
                    firstText(payload.get("openKfId"), wc == null ? "" : safe(wc.getOpenKfId())));
        }
        return checkView(result);
    }

    public Map<String, Object> testCapability(Long orgId, String capability) {
        String cap = normalizeCapability(capability);
        WecomAccessConfig access = ensureAccessConfig(orgId);
        WecomConfig wc = wecomService.config(orgId);
        WecomCustomerConfig cc = customerConfig(orgId);
        boolean provider = isProvider(orgId, wc, access);
        WecomProviderAuth auth = provider ? providerTokenService.activeAuthByOrg(orgId) : null;
        String corpId = effectiveCorpId(orgId, access, wc, cc, provider, auth);
        String secret = "";
        if (CAP_ADDRESS_BOOK.equals(cap)) {
            secret = addressBookSecret(wc);
        } else if (CAP_CUSTOMER_CONTACT.equals(cap)) {
            WecomCapabilityState customerState = state(orgId, CAP_CUSTOMER_CONTACT);
            boolean unified = customerState != null && "UNIFIED".equalsIgnoreCase(safe(customerState.getSecretMode()));
            secret = customerSecret(wc, cc, unified);
        } else if (CAP_WECOM_KF.equals(cap)) {
            secret = kfSecret(wc);
        }
        CheckResult result = checkCapability(cap, provider, orgId, corpId, secret,
                wc == null ? "" : safe(wc.getOpenKfId()));
        WecomCapabilityState existing = state(orgId, cap);
        boolean enabled = existing == null || existing.getEnabled() == null || existing.getEnabled() == 1;
        upsertState(orgId, cap, enabled ? result.status() : "DISABLED", enabled,
                existing == null ? null : existing.getSecretMode(), result.message());
        if (CAP_CUSTOMER_CONTACT.equals(cap) && !provider && cc != null) {
            String permission = result.ok() ? "OK" : ("NO_PERMISSION".equals(result.status())
                    ? "NO_PERMISSION" : ("INVALID_SECRET".equals(result.status()) ? "ERROR" : "ERROR"));
            String scope = result.ok() ? String.valueOf(result.details().getOrDefault("scopeStatus", "OK")) : null;
            recordCustomerStatus(orgId, permission, scope, result.ok() ? "" : result.message());
        }
        return checkView(result);
    }

    public Map<String, Object> toggleCapability(Long orgId, String capability, boolean enabled) {
        String cap = normalizeCapability(capability);
        WecomAccessConfig access = ensureAccessConfig(orgId);
        WecomConfig wc = wecomService.config(orgId);
        WecomCustomerConfig cc = customerConfig(orgId);
        boolean provider = isProvider(orgId, wc, access);
        WecomCapabilityState existing = state(orgId, cap);
        String secretMode = existing == null ? null : existing.getSecretMode();
        upsertState(orgId, cap, enabled ? "PENDING" : "DISABLED", enabled, secretMode,
                enabled ? "已重新启用，请先测试连接" : "能力已停用，历史数据保留");
        if (CAP_CUSTOMER_CONTACT.equals(cap) && !provider && cc != null) {
            customerService.saveConfig(orgId, Map.of("enabled", enabled ? 1 : 0));
        }
        audit(orgId, enabled ? "ENABLE_CAPABILITY" : "DISABLE_CAPABILITY",
                cap + " " + (enabled ? "启用" : "停用"), "");
        bumpAccessVersion(orgId);
        return overview(orgId);
    }

    public Map<String, Object> healthCheck(Long orgId, boolean manual) {
        long now = System.currentTimeMillis();
        Long last = lastHealthCheckAt.get(orgId);
        if (manual && last != null && now - last < 3000) {
            throw new BizException("健康巡检过于频繁，请稍后再试");
        }
        if (!manual && last != null && now - last < 60_000) {
            return Map.of("skipped", true, "reason", "巡检过于频繁，本次跳过");
        }
        lastHealthCheckAt.put(orgId, now);
        List<Map<String, Object>> results = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        for (String cap : CAPABILITIES) {
            WecomCapabilityState st = state(orgId, cap);
            if (st != null && st.getEnabled() != null && st.getEnabled() == 0) {
                continue;
            }
            try {
                Map<String, Object> res = testCapability(orgId, cap);
                res.put("capability", cap);
                results.add(res);
                if (!Boolean.TRUE.equals(res.get("ok"))) {
                    errors.add(cap + "：" + res.get("message"));
                }
            } catch (Exception e) {
                errors.add(cap + "：" + e.getMessage());
                results.add(Map.of("capability", cap, "ok", false, "message", e.getMessage()));
            }
        }
        WecomAccessConfig access = ensureAccessConfig(orgId);
        access.setLastCheckAt(LocalDateTime.now());
        access.setLastError(errors.isEmpty() ? "" : String.join("；", errors).substring(0, Math.min(500, String.join("；", errors).length())));
        accessMapper.updateById(access);
        if (!errors.isEmpty()) {
            audit(orgId, "HEALTH_ALERT", "健康巡检发现 " + errors.size() + " 项异常："
                    + truncate(String.join("；", errors), 300), manual ? "手动巡检" : "定时巡检");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", errors.isEmpty());
        result.put("checkedAt", access.getLastCheckAt());
        result.put("results", results);
        result.put("errors", errors);
        return result;
    }

    @Scheduled(cron = "0 15 4 * * ?")
    public void scheduledHealthCheck() {
        List<WecomAccessConfig> list = accessMapper.selectList(new LambdaQueryWrapper<WecomAccessConfig>()
                .eq(WecomAccessConfig::getEnabled, 1).ne(WecomAccessConfig::getStatus, "DISCONNECTED"));
        for (WecomAccessConfig access : list) {
            try {
                healthCheck(access.getOrgId(), false);
            } catch (Exception e) {
                log.debug("scheduled wecom health check skipped org={}: {}", access.getOrgId(), e.getMessage());
            }
        }
    }

    private void recordCustomerStatus(Long orgId, String permission, String scope, String error) {
        if (orgId == null) {
            return;
        }
        LambdaUpdateWrapper<WecomCustomerConfig> update = new LambdaUpdateWrapper<WecomCustomerConfig>()
                .eq(WecomCustomerConfig::getOrgId, orgId)
                .set(WecomCustomerConfig::getPermissionStatus, permission)
                .set(WecomCustomerConfig::getLastError, error == null ? "" : error)
                .set(WecomCustomerConfig::getUpdatedAt, LocalDateTime.now());
        if (scope != null) {
            update.set(WecomCustomerConfig::getScopeStatus, scope);
        }
        customerConfigMapper.update(null, update);
    }

    // ==================== 同步与历史 ====================

    public Map<String, Object> runSync(Long orgId, String type) {
        String syncType = normalizeSyncType(type);
        LocalDateTime started = LocalDateTime.now();
        LoginUser operator = UserContext.current();
        WecomSyncLog row = new WecomSyncLog();
        row.setOrgId(orgId);
        row.setSyncType(syncType);
        row.setTriggerType("MANUAL");
        row.setStatus("RUNNING");
        row.setSuccessCount(0);
        row.setFailCount(0);
        row.setErrorText("");
        row.setActorId(operator == null ? null : operator.id());
        row.setStartedAt(started);
        syncLogMapper.insert(row);
        try {
            int success = 0;
            int fail = 0;
            String error = "";
            Map<String, Object> result;
            if ("STAFF_BIND".equals(syncType)) {
                WecomCapabilityState st = state(orgId, CAP_ADDRESS_BOOK);
                if (st != null && st.getEnabled() != null && st.getEnabled() == 0) {
                    throw new BizException("通讯录能力已停用，请先启用并测试");
                }
                result = wecomService.syncMembers(orgId, List.of());
                success = intValue(result.get("updated"));
                error = success == 0 ? safe(String.valueOf(result.getOrDefault("message", ""))) : "";
            } else if ("CUSTOMER".equals(syncType)) {
                WecomCapabilityState st = state(orgId, CAP_CUSTOMER_CONTACT);
                if (st != null && st.getEnabled() != null && st.getEnabled() == 0) {
                    throw new BizException("客户联系能力已停用，请先启用并测试");
                }
                result = customerService.syncContacts(orgId);
                success = intValue(result.get("synced"));
                fail = intValue(result.get("errors"));
                error = fail > 0 ? "部分客户同步失败：" + fail + " 条" : "";
            } else {
                WecomCapabilityState st = state(orgId, CAP_WECOM_KF);
                if (st != null && st.getEnabled() != null && st.getEnabled() == 0) {
                    throw new BizException("微信客服能力已停用，请先启用并测试");
                }
                result = wecomService.syncAll(orgId);
                success = intValue(result.get("saved"));
                fail = intValue(result.get("autoFailed"));
                Object errs = result.get("errors");
                error = errs instanceof List<?> list && !list.isEmpty() ? String.join("；", list.stream().map(String::valueOf).toList()) : "";
            }
            row.setStatus(fail > 0 ? "PARTIAL" : "SUCCESS");
            row.setSuccessCount(success);
            row.setFailCount(fail);
            row.setErrorText(truncate(error, 1000));
            row.setFinishedAt(LocalDateTime.now());
            syncLogMapper.updateById(row);
            markCapabilitySyncedByType(orgId, syncType);
            Map<String, Object> out = new LinkedHashMap<>(result);
            out.put("syncLogId", row.getId());
            out.put("syncType", syncType);
            return out;
        } catch (Exception e) {
            row.setStatus("FAILED");
            row.setFailCount(1);
            row.setErrorText(truncate(e.getMessage(), 1000));
            row.setFinishedAt(LocalDateTime.now());
            syncLogMapper.updateById(row);
            if (e instanceof BizException biz) {
                throw biz;
            }
            throw new BizException(500, e.getMessage() == null ? "同步失败" : e.getMessage());
        }
    }

    public void recordExternalSync(Long orgId, String type, int success, int fail, String error, Long actorId) {
        recordSyncRow(orgId, type, success, fail, error, actorId, "MANUAL");
    }

    public void recordScheduledSync(Long orgId, String type, int success, int fail, String error) {
        recordSyncRow(orgId, type, success, fail, error, null, "SCHEDULED");
    }

    private void recordSyncRow(Long orgId, String type, int success, int fail, String error,
                               Long actorId, String triggerType) {
        try {
            WecomSyncLog row = new WecomSyncLog();
            row.setOrgId(orgId);
            row.setSyncType(normalizeSyncType(type));
            row.setTriggerType(triggerType);
            row.setStatus(fail > 0 ? (success > 0 ? "PARTIAL" : "FAILED") : "SUCCESS");
            row.setSuccessCount(success);
            row.setFailCount(fail);
            row.setErrorText(truncate(error, 1000));
            row.setActorId(actorId);
            row.setStartedAt(LocalDateTime.now());
            row.setFinishedAt(LocalDateTime.now());
            syncLogMapper.insert(row);
            markCapabilitySyncedByType(orgId, normalizeSyncType(type));
        } catch (Exception ignored) {
            // 日志失败不影响业务
        }
    }

    private void markCapabilitySyncedByType(Long orgId, String syncType) {
        String cap = switch (syncType) {
            case "STAFF_BIND", "ORG_SYNC" -> CAP_ADDRESS_BOOK;
            case "CUSTOMER", "INHERIT" -> CAP_CUSTOMER_CONTACT;
            default -> CAP_WECOM_KF;
        };
        WecomCapabilityState st = state(orgId, cap);
        if (st != null) {
            st.setLastSyncAt(LocalDateTime.now());
            st.setUpdatedAt(LocalDateTime.now());
            capabilityMapper.updateById(st);
        }
    }

    public List<Map<String, Object>> syncLogs(Long orgId) {
        List<WecomSyncLog> rows = syncLogMapper.selectList(new LambdaQueryWrapper<WecomSyncLog>()
                .eq(WecomSyncLog::getOrgId, orgId).orderByDesc(WecomSyncLog::getId).last("limit 30"));
        List<Map<String, Object>> list = new ArrayList<>();
        for (WecomSyncLog row : rows) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", row.getId());
            view.put("syncType", row.getSyncType());
            view.put("syncTypeLabel", switch (safe(row.getSyncType())) {
                case "STAFF_BIND" -> "成员绑定同步";
                case "CUSTOMER" -> "客户同步";
                case "KF_ACCOUNT" -> "客服账号同步";
                case "ORG_SYNC" -> "组织自动同步";
                case "DEPARTMENT" -> "部门同步";
                case "INHERIT" -> "客户继承";
                default -> safe(row.getSyncType());
            });
            view.put("triggerType", row.getTriggerType());
            view.put("status", row.getStatus());
            view.put("successCount", row.getSuccessCount() == null ? 0 : row.getSuccessCount());
            view.put("failCount", row.getFailCount() == null ? 0 : row.getFailCount());
            view.put("errorText", safe(row.getErrorText()));
            view.put("actorId", row.getActorId());
            view.put("startedAt", row.getStartedAt());
            view.put("finishedAt", row.getFinishedAt());
            list.add(view);
        }
        return list;
    }

    // ==================== 回调配置 ====================

    public Map<String, Object> saveCallbackUrl(Long orgId, Map<String, Object> body) {
        String capability = text(body.get("capability"));
        if (!CAP_CUSTOMER_CONTACT.equalsIgnoreCase(capability) && !CAP_WECOM_APP_CALLBACK.equalsIgnoreCase(capability)) {
            throw new BizException("不支持的回调类型");
        }
        String url = text(body.get("callbackUrl"));
        if (notBlank(url) && (url.length() > 300 || !url.matches("^https?://[^\\s]+$"))) {
            throw new BizException("回调 URL 必须是 http:// 或 https:// 开头的完整地址");
        }
        WecomAccessConfig access = ensureAccessConfig(orgId);
        WecomConfig wc = wecomService.config(orgId);
        WecomCustomerConfig cc = customerConfig(orgId);
        if (isProvider(orgId, wc, access)) {
            throw new BizException("服务商代管模式下回调由服务商统一配置，机构不可修改");
        }
        if (CAP_CUSTOMER_CONTACT.equalsIgnoreCase(capability)) {
            if (cc == null) {
                throw new BizException("请先配置客户联系 Secret");
            }
            cc.setCallbackUrl(url);
            cc.setUpdatedAt(LocalDateTime.now());
            customerConfigMapper.updateById(cc);
        } else {
            if (wc == null) {
                throw new BizException("请先配置企业微信主体");
            }
            wc.setCallbackUrl(url);
            wc.setUpdatedAt(LocalDateTime.now());
            wecomConfigMapper.updateById(wc);
        }
        audit(orgId, "SAVE_CALLBACK_URL", capability + " 回调 URL：" + url, text(body.get("reason")));
        return overview(orgId);
    }

    public Map<String, Object> generateCallbackKey(Long orgId, String capability) {
        String cap = normalizeCallbackCapability(capability);
        WecomAccessConfig access = ensureAccessConfig(orgId);
        WecomConfig wc = wecomService.config(orgId);
        if (isProvider(orgId, wc, access)) {
            throw new BizException("服务商代管模式下回调密钥由服务商统一配置，机构不可生成");
        }
        String token = randomKey(24);
        String aesKey = randomKey(43);
        WecomCallbackState state = callbackState(orgId, cap);
        LocalDateTime now = LocalDateTime.now();
        if (state == null) {
            state = new WecomCallbackState();
            state.setOrgId(orgId);
            state.setCapability(cap);
            state.setScope("ORG");
            state.setStatus("PENDING_ACTIVATION");
            state.setPendingToken(token);
            state.setPendingAesKey(aesKey);
            state.setPendingVerified(0);
            state.setUpdatedAt(now);
            callbackMapper.insert(state);
        } else {
            state.setScope("ORG");
            state.setPendingToken(token);
            state.setPendingAesKey(aesKey);
            state.setPendingVerified(0);
            state.setStatus("PENDING_ACTIVATION");
            state.setLastError("");
            state.setUpdatedAt(now);
            callbackMapper.updateById(state);
        }
        audit(orgId, "GENERATE_CALLBACK_KEY", cap + " 生成候选回调密钥（待激活）", "");
        Map<String, Object> view = callbackView(orgId, cap, false, null, wc, customerConfig(orgId));
        view.put("pendingToken", token);
        view.put("pendingAesKey", aesKey);
        view.put("hasPending", true);
        return view;
    }

    public Map<String, Object> activateCallbackKey(Long orgId, String capability) {
        String cap = normalizeCallbackCapability(capability);
        WecomAccessConfig access = ensureAccessConfig(orgId);
        WecomConfig wc = wecomService.config(orgId);
        if (isProvider(orgId, wc, access)) {
            throw new BizException("服务商代管模式下回调密钥由服务商统一配置，机构不可激活");
        }
        WecomCallbackState state = callbackState(orgId, cap);
        if (state == null || !notBlank(state.getPendingToken()) || !notBlank(state.getPendingAesKey())) {
            throw new BizException("当前没有待激活的回调密钥，请先生成候选密钥");
        }
        if (state.getPendingVerified() == null || state.getPendingVerified() != 1) {
            throw new BizException("候选回调密钥尚未通过企业微信回调验证：请先把候选 Token / EncodingAESKey 填入企微后台并保存，收到企微验证请求后再激活");
        }
        if (state.getPendingToken().length() < 16 || state.getPendingAesKey().length() != 43) {
            throw new BizException("回调密钥格式不正确，请重新生成");
        }
        LocalDateTime now = LocalDateTime.now();
        if (CAP_CUSTOMER_CONTACT.equals(cap)) {
            WecomCustomerConfig cc = customerConfig(orgId);
            if (cc == null) {
                throw new BizException("请先配置客户联系 Secret");
            }
            cc.setToken(state.getPendingToken());
            cc.setEncodingAesKey(state.getPendingAesKey());
            cc.setUpdatedAt(now);
            customerConfigMapper.updateById(cc);
        } else {
            if (wc == null) {
                throw new BizException("请先配置企业微信主体");
            }
            wc.setToken(state.getPendingToken());
            wc.setEncodingAesKey(state.getPendingAesKey());
            wc.setUpdatedAt(now);
            wecomConfigMapper.updateById(wc);
        }
        state.setToken(state.getPendingToken());
        state.setAesKey(state.getPendingAesKey());
        state.setPendingToken("");
        state.setPendingAesKey("");
        state.setPendingVerified(0);
        state.setStatus("OK");
        state.setLastTestAt(now);
        state.setLastError("");
        state.setUpdatedAt(now);
        callbackMapper.updateById(state);
        audit(orgId, "ACTIVATE_CALLBACK_KEY", cap + " 回调密钥已激活", "");
        return overview(orgId);
    }

    public Map<String, Object> testCallback(Long orgId, String capability) {
        String cap = normalizeCallbackCapability(capability);
        WecomAccessConfig access = ensureAccessConfig(orgId);
        WecomConfig wc = wecomService.config(orgId);
        boolean provider = isProvider(orgId, wc, access);
        if (provider) {
            WecomProviderAuth auth = providerTokenService.activeAuthByOrg(orgId);
            boolean ok = auth != null;
            return Map.of("ok", ok, "status", ok ? "OK" : "PENDING",
                    "message", ok ? "服务商回调由 suite 统一配置，授权状态正常" : "服务商尚未授权，无法接收回调");
        }
        WecomCustomerConfig cc = customerConfig(orgId);
        String token = CAP_CUSTOMER_CONTACT.equals(cap) ? (cc == null ? "" : safe(cc.getToken()))
                : (wc == null ? "" : safe(wc.getToken()));
        String aes = CAP_CUSTOMER_CONTACT.equals(cap) ? (cc == null ? "" : safe(cc.getEncodingAesKey()))
                : (wc == null ? "" : safe(wc.getEncodingAesKey()));
        boolean ok = token.length() >= 16 && aes.length() == 43;
        String message = ok ? "回调密钥格式校验通过，最近回调时间可在页面查看"
                : "回调 Token 或 EncodingAESKey 未配置/格式不正确";
        WecomCallbackState state = callbackState(orgId, cap);
        LocalDateTime now = LocalDateTime.now();
        if (state == null) {
            state = new WecomCallbackState();
            state.setOrgId(orgId);
            state.setCapability(cap);
            state.setScope("ORG");
            state.setStatus(ok ? "OK" : "CALLBACK_ERROR");
            state.setLastTestAt(now);
            state.setLastError(ok ? "" : message);
            state.setUpdatedAt(now);
            callbackMapper.insert(state);
        } else {
            // 候选密钥待验证期间，测试回调不改写待激活状态
            if (!notBlank(state.getPendingToken())) {
                state.setStatus(ok ? "OK" : "CALLBACK_ERROR");
            }
            state.setLastTestAt(now);
            state.setLastError(ok ? (notBlank(state.getPendingToken()) ? "候选密钥待企业微信验证请求" : "") : message);
            state.setUpdatedAt(now);
            callbackMapper.updateById(state);
        }
        return Map.of("ok", ok, "status", ok ? "OK" : "CALLBACK_ERROR", "message", message);
    }

    // ==================== 更换主体 / 解除接入 / 回滚 ====================

    public Map<String, Object> changeSubjectPrecheck(Long orgId, Map<String, Object> body) {
        Map<String, Object> payload = body == null ? Map.of() : body;
        WecomAccessConfig access = ensureAccessConfig(orgId);
        WecomConfig wc = wecomService.config(orgId);
        if (isProvider(orgId, wc, access)) {
            throw new BizException("当前为服务商代管模式，请通过服务商重新授权更换主体");
        }
        String newCorpId = text(payload.get("corpId"));
        if (!notBlank(newCorpId)) {
            throw new BizException("请填写新的企业ID（CorpID）");
        }
        if (!newCorpId.startsWith("ww")) {
            throw new BizException("企业ID 格式不正确，应以 ww 开头");
        }
        assertCorpIdUnique(orgId, newCorpId);
        String appSecret = firstText(payload.get("appSecret"), payload.get("addressBookSecret"));
        String contactSecret = firstText(payload.get("contactSecret"));
        boolean useAB = flag(payload.get("useAddressBookSecret"));
        if (useAB && notBlank(appSecret)) {
            contactSecret = appSecret;
        }
        String kfSecret = firstText(payload.get("kfSecret"));
        String openKfId = text(payload.get("openKfId"));
        List<Map<String, Object>> caps = new ArrayList<>();
        boolean anyOk = false;
        caps.add(subjectCapResult(CAP_ADDRESS_BOOK, "通讯录与员工同步", newCorpId, appSecret,
                secret -> checkAddressBook(false, orgId, newCorpId, secret)));
        if (useAB) {
            caps.add(subjectCapResult(CAP_CUSTOMER_CONTACT, "客户联系与群发", newCorpId,
                    notBlank(contactSecret) ? contactSecret : appSecret,
                    secret -> checkCustomerContact(false, orgId, newCorpId, secret)));
        } else {
            caps.add(subjectCapResult(CAP_CUSTOMER_CONTACT, "客户联系与群发", newCorpId, contactSecret,
                    secret -> checkCustomerContact(false, orgId, newCorpId, secret)));
        }
        caps.add(subjectCapResult(CAP_WECOM_KF, "微信客服会话", newCorpId, kfSecret,
                secret -> checkWecomKf(false, orgId, newCorpId, secret, openKfId)));
        for (Map<String, Object> cap : caps) {
            if (Boolean.TRUE.equals(cap.get("ok"))) {
                anyOk = true;
            }
        }
        long contacts = contactMapper.selectCount(new LambdaQueryWrapper<WecomCustomerContact>()
                .eq(WecomCustomerContact::getOrgId, orgId).ne(WecomCustomerContact::getStatus, "ARCHIVED"));
        long boundStaff = userMapper.selectCount(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId).isNotNull(SysUser::getWecomUserId).ne(SysUser::getWecomUserId, ""));
        long groupTasks = groupTaskMapper.selectCount(new LambdaQueryWrapper<WecomGroupSendTask>()
                .eq(WecomGroupSendTask::getOrgId, orgId));
        Map<String, Object> impact = new LinkedHashMap<>();
        impact.put("contactCount", contacts);
        impact.put("staffBindingCount", boundStaff);
        impact.put("groupTaskCount", groupTasks);
        impact.put("note", "更换主体后旧主体的 external_userid / wecom_userid 可能失效；旧客户关系会标记为历史主体且不再进入群发预览，需重新同步");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("corpId", newCorpId);
        result.put("capabilities", caps);
        result.put("anyOk", anyOk);
        result.put("impact", impact);
        result.put("callback", Map.of("status", "PENDING", "message", "更换主体后请重新测试回调配置"));
        return result;
    }

    private Map<String, Object> subjectCapResult(String capability, String label, String corpId,
                                                 String secret, java.util.function.Function<String, CheckResult> checker) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("capability", capability);
        row.put("label", label);
        if (!notBlank(secret)) {
            row.put("ok", false);
            row.put("status", "NOT_CONFIGURED");
            row.put("message", "请填写新主体的该能力 Secret（或取消勾选统一 Secret 后单独填写）");
            row.put("details", Map.of());
            return row;
        }
        CheckResult check = checker.apply(secret);
        row.put("ok", check.ok());
        row.put("status", check.status());
        row.put("message", check.message());
        row.put("details", check.details());
        return row;
    }

    public Map<String, Object> applySubjectChange(Long orgId, Map<String, Object> body) {
        Map<String, Object> payload = body == null ? Map.of() : body;
        String reason = text(payload.get("reason"));
        if (!notBlank(reason)) {
            throw new BizException("请填写更换主体的原因");
        }
        Map<String, Object> precheck = changeSubjectPrecheck(orgId, payload);
        boolean anyOk = Boolean.TRUE.equals(precheck.get("anyOk"));
        boolean force = flag(payload.get("force"));
        if (!anyOk) {
            if (!force) {
                throw new BizException("新主体所有已填写凭据预检均未通过，已阻止切换；请先修正凭据或由平台管理员强制切换");
            }
            if (!isHighRiskOperator()) {
                throw new BizException("仅平台管理员可在全部凭据预检失败时强制更换主体");
            }
        }
        WecomAccessConfig access = ensureAccessConfig(orgId);
        WecomConfig wc = wecomService.config(orgId);
        WecomCustomerConfig cc = customerConfig(orgId);
        String oldCorpId = effectiveCorpId(orgId, access, wc, cc, false, null);
        WecomConfigSnapshot snapshot = saveSnapshot(orgId, "SUBJECT_CHANGE", reason);
        String newCorpId = text(payload.get("corpId"));
        LocalDateTime now = LocalDateTime.now();
        boolean useAB = flag(payload.get("useAddressBookSecret"));
        String appSecret = firstText(payload.get("appSecret"), payload.get("addressBookSecret"));
        String contactSecret = firstText(payload.get("contactSecret"));
        if (useAB && notBlank(appSecret)) {
            contactSecret = appSecret;
        }
        String kfSecret = firstText(payload.get("kfSecret"));
        String openKfId = text(payload.get("openKfId"));

        // 旧主体客户关系归档，避免新主体群发命中旧 external_userid
        try {
            contactMapper.update(null, new LambdaUpdateWrapper<WecomCustomerContact>()
                    .eq(WecomCustomerContact::getOrgId, orgId)
                    .ne(WecomCustomerContact::getStatus, "ARCHIVED")
                    .set(WecomCustomerContact::getStatus, "ARCHIVED")
                    .set(WecomCustomerContact::getUpdatedAt, now));
            groupTaskMapper.update(null, new LambdaUpdateWrapper<WecomGroupSendTask>()
                    .eq(WecomGroupSendTask::getOrgId, orgId)
                    .in(WecomGroupSendTask::getStatus, List.of("WAITING_STAFF_CONFIRM", "SENDING"))
                    .set(WecomGroupSendTask::getStatus, "EXPIRED")
                    .set(WecomGroupSendTask::getUpdatedAt, now));
            // 旧主体客服账号停用并清游标；旧会话保留为历史主体会话（按 corp_id 隔离），新主体同步后重新启用新账号
            wecomService.archiveOldSubjectKf(orgId);
        } catch (Exception e) {
            log.warn("archive old subject data failed org={}: {}", orgId, e.getMessage());
        }

        access.setCorpId(newCorpId);
        access.setStatus("ACTIVE");
        access.setEnabled(1);
        access.setVersion((access.getVersion() == null ? 1 : access.getVersion()) + 1);
        access.setLastError("");
        access.setUpdatedAt(now);
        accessMapper.updateById(access);

        boolean isNewWc = wc == null;
        if (wc == null) {
            wc = new WecomConfig();
            wc.setOrgId(orgId);
            wc.setMode("WECOM");
            wc.setAccessMode(SELF);
            wc.setEnabled(1);
        }
        wc.setCorpId(newCorpId);
        if (notBlank(appSecret)) {
            wc.setAppSecret(appSecret);
        }
        if (notBlank(kfSecret)) {
            if ("STANDALONE".equalsIgnoreCase(wecomService.mode(wc))) {
                wc.setStandaloneSecret(kfSecret);
            } else {
                wc.setSecret(kfSecret);
            }
        }
        if (notBlank(openKfId)) {
            wc.setOpenKfId(openKfId);
        } else if (!newCorpId.equalsIgnoreCase(safe(oldCorpId))) {
            // 更换主体且未指定新客服账号：清空旧主体默认 openKfId，等待新主体同步账号后自动回填
            wc.setOpenKfId("");
        }
        wc.setUpdatedAt(now);
        if (isNewWc) {
            wecomConfigMapper.insert(wc);
        } else {
            wecomConfigMapper.updateById(wc);
        }

        boolean isNewCc = cc == null;
        if (cc == null) {
            cc = new WecomCustomerConfig();
            cc.setOrgId(orgId);
            cc.setAccessMode(SELF);
            cc.setEnabled(1);
            cc.setWelcomeEnabled(1);
            cc.setCreatedAt(now);
        }
        cc.setCorpId(newCorpId);
        if (notBlank(contactSecret)) {
            cc.setContactSecret(contactSecret);
        }
        cc.setUpdatedAt(now);
        if (isNewCc) {
            customerConfigMapper.insert(cc);
        } else {
            customerConfigMapper.updateById(cc);
        }

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> capResults = (List<Map<String, Object>>) precheck.get("capabilities");
        for (Map<String, Object> cap : capResults) {
            String capability = String.valueOf(cap.get("capability"));
            boolean ok = Boolean.TRUE.equals(cap.get("ok"));
            String secretMode = CAP_CUSTOMER_CONTACT.equals(capability) ? (useAB ? "UNIFIED" : "SEPARATE") : null;
            upsertState(orgId, capability, ok ? "OK" : "PENDING", true, secretMode,
                    ok ? "" : String.valueOf(cap.get("message")));
        }
        WecomCallbackState cb = callbackState(orgId, CAP_CUSTOMER_CONTACT);
        if (cb != null) {
            cb.setStatus("PENDING");
            cb.setLastError("企业主体已更换，请重新验证回调配置");
            cb.setUpdatedAt(now);
            callbackMapper.updateById(cb);
        }
        audit(orgId, "SUBJECT_CHANGE",
                "更换企业主体：" + safe(oldCorpId) + " → " + newCorpId + "，快照 #" + snapshot.getId(), reason);
        Map<String, Object> result = new LinkedHashMap<>(overview(orgId));
        result.put("snapshotId", snapshot.getId());
        result.put("archivedContacts", true);
        return result;
    }

    public Map<String, Object> disconnect(Long orgId, String reason) {
        if (!notBlank(reason)) {
            throw new BizException("请填写解除接入的原因");
        }
        ensureAccessConfig(orgId);
        saveSnapshot(orgId, "DISCONNECT", reason);
        LocalDateTime now = LocalDateTime.now();
        WecomAccessConfig access = access(orgId);
        access.setStatus("DISCONNECTED");
        access.setEnabled(0);
        access.setUpdatedAt(now);
        accessMapper.updateById(access);
        WecomConfig wc = wecomService.config(orgId);
        if (wc != null) {
            wc.setEnabled(0);
            wc.setUpdatedAt(now);
            wecomConfigMapper.updateById(wc);
        }
        WecomCustomerConfig cc = customerConfig(orgId);
        if (cc != null) {
            cc.setEnabled(0);
            cc.setUpdatedAt(now);
            customerConfigMapper.updateById(cc);
        }
        for (String cap : CAPABILITIES) {
            WecomCapabilityState st = state(orgId, cap);
            if (st != null) {
                st.setEnabled(0);
                st.setStatus("DISABLED");
                st.setLastError("接入已解除");
                st.setUpdatedAt(now);
                capabilityMapper.updateById(st);
            }
        }
        audit(orgId, "DISCONNECT", "解除企业微信接入", reason);
        return overview(orgId);
    }

    public Map<String, Object> releaseCorpId(Long orgId, String reason) {
        if (!notBlank(reason)) {
            throw new BizException("请填写释放 CorpID 的原因");
        }
        WecomAccessConfig access = ensureAccessConfig(orgId);
        String old = access.getCorpId();
        access.setCorpId("");
        access.setUpdatedAt(LocalDateTime.now());
        accessMapper.updateById(access);
        WecomConfig wc = wecomService.config(orgId);
        if (wc != null) {
            wc.setCorpId("");
            wecomConfigMapper.updateById(wc);
        }
        WecomCustomerConfig cc = customerConfig(orgId);
        if (cc != null) {
            cc.setCorpId("");
            customerConfigMapper.updateById(cc);
        }
        audit(orgId, "RELEASE_CORP_ID", "释放 CorpID：" + safe(old), reason);
        return overview(orgId);
    }

    public Map<String, Object> rollback(Long orgId, Long snapshotId, String reason) {
        WecomConfigSnapshot snapshot = snapshotId == null ? null : snapshotMapper.selectById(snapshotId);
        if (snapshot == null || !Objects.equals(snapshot.getOrgId(), orgId)) {
            throw new BizException("配置快照不存在或不属于当前机构");
        }
        Map<String, Object> rollbackSummary;
        try {
            rollbackSummary = restoreSnapshot(orgId, snapshot.getSnapshotJson());
            audit(orgId, "ROLLBACK", "回滚配置到快照 #" + snapshotId + "：" + rollbackSummary.get("message"),
                    reason == null ? "" : reason);
        } catch (Exception e) {
            audit(orgId, "ROLLBACK_FAILED", "回滚快照 #" + snapshotId + " 失败：" + e.getMessage(),
                    reason == null ? "" : reason);
            throw new BizException(500, "配置回滚失败：" + e.getMessage());
        }
        Map<String, Object> result = new LinkedHashMap<>(overview(orgId));
        result.put("rolledBackSnapshotId", snapshotId);
        result.put("rollbackSummary", rollbackSummary);
        return result;
    }

    private WecomConfigSnapshot saveSnapshot(Long orgId, String action, String reason) {
        LoginUser actor = UserContext.current();
        Map<String, Object> data = new LinkedHashMap<>();
        WecomAccessConfig access = ensureAccessConfig(orgId);
        WecomConfig wc = wecomService.config(orgId);
        WecomCustomerConfig cc = customerConfig(orgId);
        data.put("corpId", access.getCorpId());
        data.put("corpName", access.getCorpName());
        data.put("accessMode", access.getAccessMode());
        data.put("status", access.getStatus());
        data.put("enabled", access.getEnabled());
        data.put("wecom", wc);
        data.put("customer", cc);
        Map<String, WecomCapabilityState> caps = new LinkedHashMap<>();
        for (String cap : CAPABILITIES) {
            WecomCapabilityState st = state(orgId, cap);
            if (st != null) {
                caps.put(cap, st);
            }
        }
        data.put("capabilities", caps);
        List<WecomCallbackState> callbacks = callbackMapper.selectList(new LambdaQueryWrapper<WecomCallbackState>()
                .eq(WecomCallbackState::getOrgId, orgId));
        data.put("callbacks", callbacks);
        WecomConfigSnapshot snapshot = new WecomConfigSnapshot();
        snapshot.setOrgId(orgId);
        snapshot.setAction(action);
        snapshot.setReason(reason == null ? "" : reason);
        try {
            snapshot.setSnapshotJson(objectMapper.writeValueAsString(data));
        } catch (Exception e) {
            throw new BizException(500, "保存配置快照失败");
        }
        snapshot.setActorId(actor == null ? null : actor.id());
        snapshot.setActorName(actor == null ? "" : safe(actor.name()));
        snapshot.setCreatedAt(LocalDateTime.now());
        snapshotMapper.insert(snapshot);
        return snapshot;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> restoreSnapshot(Long orgId, String json) throws Exception {
        JsonNode root = objectMapper.readTree(json);
        List<String> restored = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        WecomAccessConfig access = ensureAccessConfig(orgId);
        access.setCorpId(textNode(root, "corpId"));
        access.setCorpName(textNode(root, "corpName"));
        access.setAccessMode(textNode(root, "accessMode"));
        access.setStatus(textNode(root, "status"));
        access.setEnabled(root.path("enabled").isMissingNode() ? 1 : root.path("enabled").asInt(1));
        access.setVersion((access.getVersion() == null ? 1 : access.getVersion()) + 1);
        access.setUpdatedAt(LocalDateTime.now());
        accessMapper.updateById(access);
        restored.add("企业主体");

        if (root.has("wecom") && !root.get("wecom").isNull()) {
            WecomConfig incoming = objectMapper.treeToValue(root.get("wecom"), WecomConfig.class);
            WecomConfig current = wecomService.config(orgId);
            incoming.setId(current == null ? null : current.getId());
            incoming.setOrgId(orgId);
            if (current == null) {
                wecomConfigMapper.insert(incoming);
            } else {
                wecomConfigMapper.updateById(incoming);
            }
            restored.add("企微基础配置");
        }
        if (root.has("customer") && !root.get("customer").isNull()) {
            WecomCustomerConfig incoming = objectMapper.treeToValue(root.get("customer"), WecomCustomerConfig.class);
            WecomCustomerConfig current = customerConfig(orgId);
            incoming.setId(current == null ? null : current.getId());
            incoming.setOrgId(orgId);
            if (current == null) {
                customerConfigMapper.insert(incoming);
            } else {
                customerConfigMapper.updateById(incoming);
            }
            restored.add("客户联系配置");
        }
        int capCount = 0;
        JsonNode caps = root.path("capabilities");
        if (caps.isObject()) {
            Iterator<String> it = caps.fieldNames();
            while (it.hasNext()) {
                String cap = it.next();
                WecomCapabilityState incoming = objectMapper.treeToValue(caps.get(cap), WecomCapabilityState.class);
                WecomCapabilityState current = state(orgId, cap);
                incoming.setId(current == null ? null : current.getId());
                incoming.setOrgId(orgId);
                incoming.setCapability(cap);
                incoming.setUpdatedAt(LocalDateTime.now());
                if (current == null) {
                    capabilityMapper.insert(incoming);
                } else {
                    capabilityMapper.updateById(incoming);
                }
                capCount++;
            }
            if (capCount > 0) {
                restored.add("能力状态 " + capCount + " 项");
            }
        }
        int cbCount = 0;
        JsonNode callbacks = root.path("callbacks");
        if (callbacks.isArray()) {
            for (JsonNode node : callbacks) {
                WecomCallbackState incoming = objectMapper.treeToValue(node, WecomCallbackState.class);
                WecomCallbackState current = callbackState(orgId, incoming.getCapability());
                incoming.setId(current == null ? null : current.getId());
                incoming.setOrgId(orgId);
                incoming.setUpdatedAt(LocalDateTime.now());
                if (current == null) {
                    callbackMapper.insert(incoming);
                } else {
                    callbackMapper.updateById(incoming);
                }
                cbCount++;
            }
            if (cbCount > 0) {
                restored.add("回调配置 " + cbCount + " 项");
            }
        }
        warnings.add("配置快照不包含服务商授权记录；如当前为服务商代管，请确认授权仍有效");
        warnings.add("企微侧已失效的 external_userid、员工绑定与群发任务不会随配置回滚恢复");
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("restored", restored);
        summary.put("warnings", warnings);
        summary.put("message", "已恢复：" + String.join("、", restored));
        return summary;
    }

    public List<Map<String, Object>> auditLogs(Long orgId) {
        List<WecomConfigAudit> rows = auditMapper.selectList(new LambdaQueryWrapper<WecomConfigAudit>()
                .eq(WecomConfigAudit::getOrgId, orgId).orderByDesc(WecomConfigAudit::getId).last("limit 50"));
        List<Map<String, Object>> list = new ArrayList<>();
        for (WecomConfigAudit row : rows) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", row.getId());
            view.put("action", row.getAction());
            view.put("actionLabel", auditActionLabel(row.getAction()));
            view.put("detail", safe(row.getDetail()));
            view.put("reason", safe(row.getReason()));
            view.put("actorId", row.getActorId());
            view.put("actorName", safe(row.getActorName()));
            view.put("createdAt", row.getCreatedAt());
            list.add(view);
        }
        return list;
    }

    private List<Map<String, Object>> snapshotViews(Long orgId) {
        List<WecomConfigSnapshot> rows = snapshotMapper.selectList(new LambdaQueryWrapper<WecomConfigSnapshot>()
                .eq(WecomConfigSnapshot::getOrgId, orgId).orderByDesc(WecomConfigSnapshot::getId).last("limit 20"));
        List<Map<String, Object>> list = new ArrayList<>();
        for (WecomConfigSnapshot row : rows) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", row.getId());
            view.put("action", row.getAction());
            view.put("actionLabel", snapshotActionLabel(row.getAction()));
            view.put("reason", safe(row.getReason()));
            view.put("actorName", safe(row.getActorName()));
            view.put("createdAt", row.getCreatedAt());
            list.add(view);
        }
        return list;
    }

    private void audit(Long orgId, String action, String detail, String reason) {
        try {
            LoginUser actor = UserContext.current();
            WecomConfigAudit row = new WecomConfigAudit();
            row.setOrgId(orgId);
            row.setAction(action);
            row.setDetail(truncate(detail, 1000));
            row.setReason(truncate(reason, 300));
            row.setActorId(actor == null ? null : actor.id());
            row.setActorName(actor == null ? "" : safe(actor.name()));
            row.setCreatedAt(LocalDateTime.now());
            auditMapper.insert(row);
        } catch (Exception e) {
            log.debug("wecom access audit failed: {}", e.getMessage());
        }
    }

    // ==================== 兼容守卫：CorpID 唯一 / 旧写接口 ====================

    public void assertCorpIdUnique(Long orgId, String corpId) {
        if (!notBlank(corpId)) {
            return;
        }
        String normalized = corpId.trim();
        WecomAccessConfig otherAccess = accessMapper.selectOne(new LambdaQueryWrapper<WecomAccessConfig>()
                .ne(WecomAccessConfig::getOrgId, orgId)
                .eq(WecomAccessConfig::getCorpId, normalized).last("limit 1"));
        if (otherAccess != null) {
            throw new BizException("该企业ID已被机构「" + orgLabel(otherAccess.getOrgId()) + "」绑定，不能重复绑定。如需迁移，请先解除原机构绑定");
        }
        WecomConfig otherWecom = wecomConfigMapper.selectOne(new LambdaQueryWrapper<WecomConfig>()
                .ne(WecomConfig::getOrgId, orgId).eq(WecomConfig::getCorpId, normalized).last("limit 1"));
        if (otherWecom != null) {
            throw new BizException("该企业ID已被机构「" + orgLabel(otherWecom.getOrgId()) + "」绑定，不能重复绑定。如需迁移，请先解除原机构绑定");
        }
        WecomCustomerConfig otherCustomer = customerConfigMapper.selectOne(new LambdaQueryWrapper<WecomCustomerConfig>()
                .ne(WecomCustomerConfig::getOrgId, orgId).eq(WecomCustomerConfig::getCorpId, normalized).last("limit 1"));
        if (otherCustomer != null) {
            throw new BizException("该企业ID已被机构「" + orgLabel(otherCustomer.getOrgId()) + "」绑定，不能重复绑定。如需迁移，请先解除原机构绑定");
        }
    }

    private String orgLabel(Long orgId) {
        return orgId == null ? "其他机构" : "机构 #" + orgId;
    }

    /**
     * 冻结旧配置写接口中的凭证类字段；旧页面只允许保存欢迎语、开关等非凭证配置。
     */
    public void assertLegacyCredentialWrite(Long orgId, Map<String, Object> body, String kind) {
        if (body == null) {
            return;
        }
        WecomConfig wc = wecomService.config(orgId);
        WecomCustomerConfig cc = customerConfig(orgId);
        if ("customer".equals(kind)) {
            String corpId = text(body.get("corpId"));
            if (notBlank(corpId) && wc != null && cc != null && notBlank(effectiveSelfCorp(orgId, wc, cc))
                    && !corpId.equalsIgnoreCase(effectiveSelfCorp(orgId, wc, cc))) {
                rejectLegacyCorpChange();
            }
            String secret = text(body.get("contactSecret"));
            if (notBlank(secret) && !isMasked(secret) && cc != null && !secret.equals(safe(cc.getContactSecret()))) {
                rejectLegacyCredentialChange();
            }
            String token = text(body.get("token"));
            if (notBlank(token) && (cc == null || !token.equals(safe(cc.getToken())))) {
                rejectLegacyCredentialChange();
            }
            String aes = text(body.get("encodingAesKey"));
            if (notBlank(aes) && !isMasked(aes) && (cc == null || !aes.equals(safe(cc.getEncodingAesKey())))) {
                rejectLegacyCredentialChange();
            }
        } else {
            String corpId = text(body.get("corpId"));
            if (notBlank(corpId) && wc != null && cc != null && notBlank(effectiveSelfCorp(orgId, wc, cc))
                    && !corpId.equalsIgnoreCase(effectiveSelfCorp(orgId, wc, cc))) {
                rejectLegacyCorpChange();
            }
            for (String key : List.of("secret", "appSecret", "standaloneSecret")) {
                String value = text(body.get(key));
                if (!notBlank(value) || isMasked(value)) {
                    continue;
                }
                String existing = "appSecret".equals(key) ? (wc == null ? "" : safe(wc.getAppSecret()))
                        : "standaloneSecret".equals(key) ? (wc == null ? "" : safe(wc.getStandaloneSecret()))
                        : (wc == null ? "" : safe(wc.getSecret()));
                if (!value.equals(existing)) {
                    rejectLegacyCredentialChange();
                }
            }
            String token = text(body.get("token"));
            if (notBlank(token) && (wc == null || !token.equals(safe(wc.getToken())))) {
                rejectLegacyCredentialChange();
            }
            String aes = text(body.get("encodingAesKey"));
            if (notBlank(aes) && !isMasked(aes) && (wc == null || !aes.equals(safe(wc.getEncodingAesKey())))) {
                rejectLegacyCredentialChange();
            }
        }
    }

    private String effectiveSelfCorp(Long orgId, WecomConfig wc, WecomCustomerConfig cc) {
        if (wc != null && notBlank(wc.getCorpId())) {
            return wc.getCorpId().trim();
        }
        if (cc != null && notBlank(cc.getCorpId())) {
            return cc.getCorpId().trim();
        }
        WecomAccessConfig access = access(orgId);
        return access == null ? "" : safe(access.getCorpId()).trim();
    }

    private void rejectLegacyCorpChange() {
        throw new BizException(409, "企业主体配置已统一到「渠道设置 → 企业微信接入」，请前往统一配置页修改 CorpID");
    }

    private void rejectLegacyCredentialChange() {
        throw new BizException(409, "Secret / 回调密钥已统一到「渠道设置 → 企业微信接入」，请前往统一配置页修改并完成预检");
    }

    private boolean isMasked(String value) {
        return value != null && value.contains("****");
    }

    // ==================== 企微接口检查 ====================

    private record CheckResult(boolean ok, String status, String message, Map<String, Object> details) {
    }

    private Map<String, Object> checkView(CheckResult result) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("ok", result.ok());
        map.put("status", result.status());
        map.put("statusLabel", statusLabel(result.status()));
        map.put("message", result.message());
        map.put("details", result.details() == null ? Map.of() : result.details());
        return map;
    }

    private CheckResult checkCapability(String capability, boolean provider, Long orgId, String corpId,
                                        String secret, String openKfId) {
        if (CAP_ADDRESS_BOOK.equals(capability)) {
            return checkAddressBook(provider, orgId, corpId, secret);
        }
        if (CAP_CUSTOMER_CONTACT.equals(capability)) {
            return checkCustomerContact(provider, orgId, corpId, secret);
        }
        if (CAP_WECOM_KF.equals(capability)) {
            return checkWecomKf(provider, orgId, corpId, secret, openKfId);
        }
        throw new BizException("不支持的能力类型：" + capability);
    }

    private CheckResult checkAddressBook(boolean provider, Long orgId, String corpId, String secret) {
        if (!provider && (!notBlank(corpId) || !notBlank(secret))) {
            return new CheckResult(false, "NOT_CONFIGURED", "请先填写企业ID与具备通讯录权限的企业应用 Secret", Map.of());
        }
        try {
            String token = accessToken(provider, orgId, corpId, secret);
            List<Long> visibleDepts = visibleDepartmentIds(token);
            if (visibleDepts.isEmpty()) {
                return new CheckResult(false, "SCOPE_ERROR",
                        "通讯录接口连通，但当前应用可见范围为空：请在企业微信管理后台 → 应用管理 → 该应用 → 可见范围 添加部门或成员",
                        Map.of("visibleDeptCount", 0));
            }
            List<JsonNode> users = fetchVisibleUsers(token, visibleDepts);
            int count = users.size();
            if (count == 0) {
                return new CheckResult(false, "SCOPE_ERROR",
                        "通讯录接口连通，但应用可见范围内暂无在职成员：请检查企业微信应用「可见范围」是否包含目标部门或成员",
                        Map.of("visibleDeptCount", visibleDepts.size(), "memberCount", 0));
            }
            boolean mobile = false;
            for (JsonNode user : users) {
                if (notBlank(user.path("mobile").asText(""))) {
                    mobile = true;
                    break;
                }
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("memberCount", count);
            details.put("visibleDeptCount", visibleDepts.size());
            details.put("mobileAvailable", mobile);
            String message = "通讯录接口连通正常，可见成员 " + count + " 人" + (mobile ? "" : "；未返回手机号");
            return new CheckResult(true, "OK", message, details);
        } catch (ApiFailure e) {
            return fromApiFailure(e);
        } catch (Exception e) {
            return new CheckResult(false, "UNREACHABLE", "通讯录接口请求失败，请稍后重试", Map.of());
        }
    }

    /** 读取当前应用可见范围内的部门列表；第三方应用未勾选根部门时 department_id=1 会返回 60011，需按可见部门逐个读取成员 */
    private List<Long> visibleDepartmentIds(String token) {
        JsonNode data = getJson(API + "/department/list?access_token=" + encode(token));
        List<Long> ids = new ArrayList<>();
        for (JsonNode dept : data.path("department")) {
            long id = dept.path("id").asLong(0);
            if (id > 0 && !ids.contains(id)) {
                ids.add(id);
            }
        }
        return ids;
    }

    private List<JsonNode> fetchVisibleUsers(String token, List<Long> visibleDepts) {
        Map<String, JsonNode> byId = new LinkedHashMap<>();
        if (visibleDepts.contains(1L)) {
            JsonNode data = getJson(API + "/user/list?access_token=" + encode(token)
                    + "&department_id=1&fetch_child=1");
            for (JsonNode user : data.path("userlist")) {
                String userId = user.path("userid").asText("");
                if (notBlank(userId)) {
                    byId.putIfAbsent(userId, user);
                }
            }
            return new ArrayList<>(byId.values());
        }
        for (Long deptId : visibleDepts) {
            try {
                JsonNode data = getJson(API + "/user/list?access_token=" + encode(token)
                        + "&department_id=" + deptId + "&fetch_child=0");
                for (JsonNode user : data.path("userlist")) {
                    String userId = user.path("userid").asText("");
                    if (notBlank(userId)) {
                        byId.putIfAbsent(userId, user);
                    }
                }
            } catch (ApiFailure e) {
                if (e.code == 60011) {
                    continue;
                }
                throw e;
            }
        }
        return new ArrayList<>(byId.values());
    }

    private CheckResult checkCustomerContact(boolean provider, Long orgId, String corpId, String secret) {
        if (!provider && (!notBlank(corpId) || !notBlank(secret))) {
            return new CheckResult(false, "NOT_CONFIGURED", "请先填写企业ID与客户联系 Secret", Map.of());
        }
        try {
            String token = accessToken(provider, orgId, corpId, secret);
            JsonNode data = getJson(API + "/externalcontact/get_follow_user_list?access_token=" + encode(token));
            int count = data.path("follow_user").size();
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("followUsers", count);
            details.put("scopeStatus", count > 0 ? "OK" : "EMPTY");
            if (count == 0) {
                return new CheckResult(false, "SCOPE_ERROR",
                        "客户联系接口连通正常，但当前应用可见范围内没有配置客户联系功能的成员：请在企业微信管理后台「客户与上下游 → 客户联系 → 使用范围」添加成员，并确认应用「可见范围」包含这些成员；服务商代管还需服务商应用具备「企业客户权限 → 客户基础信息」权限",
                        details);
            }
            Map<String, Object> scope = new LinkedHashMap<>();
            return new CheckResult(true, "OK", "客户联系接口连通正常，使用范围内有 " + count + " 位成员", details);
        } catch (ApiFailure e) {
            return fromApiFailure(e);
        } catch (Exception e) {
            return new CheckResult(false, "UNREACHABLE", "客户联系接口请求失败，请稍后重试", Map.of());
        }
    }

    private CheckResult checkWecomKf(boolean provider, Long orgId, String corpId, String secret, String openKfId) {
        if (!provider && (!notBlank(corpId) || !notBlank(secret))) {
            return new CheckResult(false, "NOT_CONFIGURED", "请先填写企业ID与微信客服 Secret", Map.of());
        }
        try {
            String token = accessToken(provider, orgId, corpId, secret);
            ObjectNode body = objectMapper.createObjectNode();
            body.put("offset", 0);
            body.put("limit", 100);
            JsonNode data = postJson(API + "/kf/account/list?access_token=" + encode(token), body);
            List<String> ids = new ArrayList<>();
            data.path("account_list").forEach(node -> ids.add(node.path("open_kfid").asText()));
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("kfAccounts", ids);
            details.put("kfAccountCount", ids.size());
            boolean kfIdOk = !notBlank(openKfId) || ids.contains(openKfId);
            details.put("kfIdOk", kfIdOk);
            if (!kfIdOk) {
                return new CheckResult(false, "SCOPE_ERROR",
                        "微信客服接口连通，但默认客服账号不存在或不在范围内", details);
            }
            return new CheckResult(true, "OK", "微信客服接口连通正常，共 " + ids.size() + " 个客服账号", details);
        } catch (ApiFailure e) {
            return fromApiFailure(e);
        } catch (Exception e) {
            return new CheckResult(false, "UNREACHABLE", "微信客服接口请求失败，请稍后重试", Map.of());
        }
    }

    private String accessToken(boolean provider, Long orgId, String corpId, String secret) {
        if (provider) {
            return providerTokenService.corpAccessTokenByOrg(orgId);
        }
        JsonNode data = getJson(API + "/gettoken?corpid=" + encode(corpId) + "&corpsecret=" + encode(secret));
        String token = data.path("access_token").asText("");
        if (!notBlank(token)) {
            throw new ApiFailure(-1, "gettoken 未返回 access_token");
        }
        return token;
    }

    private JsonNode getJson(String url) {
        return request(url, null);
    }

    private JsonNode postJson(String url, ObjectNode body) {
        return request(url, body);
    }

    private JsonNode request(String url, ObjectNode body) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json");
            if (body == null) {
                builder.GET();
            } else {
                builder.POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body), StandardCharsets.UTF_8));
            }
            HttpResponse<String> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode data = objectMapper.readTree(response.body());
            int errcode = data.path("errcode").asInt(0);
            if (errcode != 0) {
                throw new ApiFailure(errcode, data.path("errmsg").asText(""));
            }
            return data;
        } catch (ApiFailure e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(502, "企业微信接口请求失败，请检查网络后重试");
        }
    }

    private CheckResult fromApiFailure(ApiFailure e) {
        int code = e.code;
        String status;
        String message;
        if (code == 40001 || code == 40013 || code == 40014 || code == 41002 || code == 41004) {
            status = "INVALID_SECRET";
            message = "Secret 无效或不属于当前企业主体（" + code + "）";
        } else if (code == 48001 || code == 48002) {
            status = "NO_PERMISSION";
            message = "接口未授权权限（" + code + "），请在企微后台检查应用权限与可调用应用配置";
        } else if (code == 60011 || code == 60111) {
            status = "NO_PERMISSION";
            message = "应用无权访问目标部门/成员（" + code + "）：请在企业微信管理后台 → 应用管理 → 该应用 → 可见范围 添加部门或成员；服务商代管还需确认服务商应用已开通通讯录/客户联系权限";
        } else if (code == 60020) {
            status = "CHECK_FAILED";
            String ip = extractIp(e.getMessage());
            message = "企业微信拒绝了当前服务器 IP" + (ip.isBlank() ? "" : "（" + ip + "）")
                    + "：请将服务器出口 IP 加入服务商后台「服务商信息 → IP 白名单」或企微应用「企业可信IP」后重试（60020）";
        } else {
            status = "CHECK_FAILED";
            message = "企业微信接口返回异常（" + code + "），请稍后重试";
        }
        return new CheckResult(false, status, message, Map.of("errcode", code));
    }

    private String extractIp(String errmsg) {
        if (!notBlank(errmsg)) {
            return "";
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("from ip:\\s*([0-9a-fA-F.:]+)").matcher(errmsg);
        return matcher.find() ? matcher.group(1) : "";
    }

    private static class ApiFailure extends RuntimeException {
        final int code;

        ApiFailure(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    // ==================== 基础工具 ====================

    private boolean isProvider(Long orgId, WecomConfig wc, WecomAccessConfig access) {
        if (wc != null && notBlank(wc.getAccessMode())) {
            return PROVIDER.equalsIgnoreCase(wc.getAccessMode());
        }
        return access != null && PROVIDER.equalsIgnoreCase(access.getAccessMode());
    }

    private String effectiveCorpId(Long orgId, WecomAccessConfig access, WecomConfig wc, WecomCustomerConfig cc,
                                   boolean provider, WecomProviderAuth auth) {
        if (provider) {
            return auth == null ? "" : safe(auth.getAuthorizedCorpId());
        }
        if (access != null && notBlank(access.getCorpId())) {
            return access.getCorpId().trim();
        }
        String legacy = selfCorp(wc, cc);
        return legacy;
    }

    private String selfCorp(WecomConfig wc, WecomCustomerConfig cc) {
        if (wc != null && notBlank(wc.getCorpId())) {
            return wc.getCorpId().trim();
        }
        if (cc != null && notBlank(cc.getCorpId())) {
            return cc.getCorpId().trim();
        }
        return "";
    }

    private String addressBookSecret(WecomConfig wc) {
        if (wc == null) {
            return "";
        }
        if (notBlank(wc.getAppSecret())) {
            return wc.getAppSecret().trim();
        }
        if ("STANDALONE".equalsIgnoreCase(wecomService.mode(wc)) && notBlank(wc.getStandaloneSecret())) {
            return wc.getStandaloneSecret().trim();
        }
        return safe(wc.getSecret()).trim();
    }

    private String customerSecret(WecomConfig wc, WecomCustomerConfig cc, boolean unified) {
        if (unified && wc != null && notBlank(wc.getAppSecret())) {
            return wc.getAppSecret().trim();
        }
        return cc == null ? "" : safe(cc.getContactSecret()).trim();
    }

    private String kfSecret(WecomConfig wc) {
        if (wc == null) {
            return "";
        }
        if ("STANDALONE".equalsIgnoreCase(wecomService.mode(wc))) {
            return safe(wc.getStandaloneSecret()).trim();
        }
        return safe(wc.getSecret()).trim();
    }

    private String customerCallbackUrl(Long orgId, boolean provider) {
        String base = baseUrl();
        return provider ? base + "/api/wecom/provider/command-callback"
                : base + "/api/wecom/customer-callback/" + orgId;
    }

    private String appCallbackUrl() {
        return baseUrl() + "/api/wecom/callback";
    }

    private String baseUrl() {
        String base = publicBaseUrl == null ? "" : publicBaseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base;
    }

    private boolean isHighRiskOperator() {
        LoginUser user = UserContext.current();
        return user != null && "PLATFORM_ADMIN".equalsIgnoreCase(user.role());
    }

    private String normalizeCapability(String capability) {
        String value = capability == null ? "" : capability.trim().toUpperCase(Locale.ROOT);
        if ("ADDRESS_BOOK".equals(value) || "ADDRESSBOOK".equals(value) || "CONTACT".equals(value)) {
            return CAP_ADDRESS_BOOK;
        }
        if ("CUSTOMER_CONTACT".equals(value) || "CUSTOMER".equals(value)) {
            return CAP_CUSTOMER_CONTACT;
        }
        if ("WECOM_KF".equals(value) || "KF".equals(value)) {
            return CAP_WECOM_KF;
        }
        return value;
    }

    private String normalizeCallbackCapability(String capability) {
        String value = capability == null ? "" : capability.trim().toUpperCase(Locale.ROOT);
        if ("WECOM_APP".equals(value) || "APP".equals(value) || "WECOM".equals(value)) {
            return CAP_WECOM_APP_CALLBACK;
        }
        return CAP_CUSTOMER_CONTACT;
    }

    private String normalizeSyncType(String type) {
        String value = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
        return switch (value) {
            case "STAFF", "STAFF_BIND", "MEMBER", "MEMBERS" -> "STAFF_BIND";
            case "CUSTOMER", "CUSTOMERS" -> "CUSTOMER";
            case "ORG_SYNC", "ORG", "AUTO" -> "ORG_SYNC";
            case "DEPARTMENT", "DEPT" -> "DEPARTMENT";
            case "INHERIT", "INHERITANCE" -> "INHERIT";
            default -> "KF_ACCOUNT";
        };
    }

    private String statusLabel(String status) {
        return switch (safe(status).toUpperCase(Locale.ROOT)) {
            case "OK" -> "正常";
            case "PENDING" -> "待检测";
            case "NOT_CONFIGURED" -> "未配置";
            case "INVALID_SECRET" -> "Secret 无效";
            case "NO_PERMISSION" -> "接口无权限";
            case "SCOPE_ERROR" -> "使用范围异常";
            case "CALLBACK_ERROR" -> "回调异常";
            case "CHECK_FAILED" -> "检测失败";
            case "UNREACHABLE" -> "接口不可达";
            case "DISABLED" -> "已停用";
            case "PENDING_ACTIVATION" -> "待激活";
            default -> safe(status);
        };
    }

    private String auditActionLabel(String action) {
        return switch (safe(action)) {
            case "SAVE_ENTITY" -> "保存企业主体";
            case "SAVE_CAPABILITY" -> "保存能力配置";
            case "SAVE_CALLBACK_URL" -> "保存回调地址";
            case "GENERATE_CALLBACK_KEY" -> "生成候选回调密钥";
            case "ACTIVATE_CALLBACK_KEY" -> "激活回调密钥";
            case "SUBJECT_CHANGE" -> "更换企业主体";
            case "DISCONNECT" -> "解除接入";
            case "RELEASE_CORP_ID" -> "释放 CorpID";
            case "ROLLBACK" -> "回滚配置";
            case "ROLLBACK_FAILED" -> "回滚失败";
            case "ENABLE_CAPABILITY" -> "启用能力";
            case "DISABLE_CAPABILITY" -> "停用能力";
            case "PROVIDER_AUTH_SUCCESS" -> "服务商授权成功";
            case "PROVIDER_AUTH_FAILED" -> "服务商授权失败";
            case "PROVIDER_AUTH_CHANGE" -> "服务商授权变更";
            case "PROVIDER_AUTH_CANCEL" -> "服务商取消授权";
            case "PROVIDER_SWITCH" -> "切换接入方式";
            case "PROVIDER_AUTH_RECALC" -> "服务商能力重算";
            case "ORG_SYNC_CONFIG", "ORG_SYNC_CONFIG_SAVE" -> "修改组织同步策略";
            case "ORG_SYNC_APPLY" -> "执行组织同步";
            case "DEPT_MAP", "DEPARTMENT_CAMPUS_MAP" -> "修改部门校区映射";
            case "DEPARTMENT_SYNC" -> "同步企微部门";
            case "STAFF_CAMPUS_APPLY" -> "批量同步员工校区";
            case "HEALTH_ALERT" -> "健康巡检告警";
            case "INHERIT_CREATE" -> "发起客户继承";
            case "INHERIT_SYNC" -> "同步继承结果";
            case "LEGACY_CONFIG_SAVE" -> "保存运营配置";
            default -> safe(action);
        };
    }

    private String snapshotActionLabel(String action) {
        return switch (safe(action)) {
            case "SUBJECT_CHANGE" -> "更换主体前快照";
            case "DISCONNECT" -> "解除接入前快照";
            default -> safe(action);
        };
    }

    private String randomKey(int length) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(alphabet.charAt(random.nextInt(alphabet.length())));
        }
        return sb.toString();
    }

    private String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private boolean flag(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        String text = String.valueOf(value).trim().toLowerCase(Locale.ROOT);
        return "true".equals(text) || "1".equals(text) || "yes".equals(text) || "on".equals(text);
    }

    private String firstText(Object... values) {
        for (Object value : values) {
            String text = text(value);
            if (notBlank(text)) {
                return text;
            }
        }
        return "";
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private String textNode(JsonNode root, String field) {
        JsonNode node = root.path(field);
        return node.isMissingNode() || node.isNull() ? "" : node.asText("");
    }

    private boolean notBlank(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private String safe(String value) {
        return value == null ? "" : value.trim();
    }

    private String safe(String value, String fallback) {
        return notBlank(value) ? value.trim() : fallback;
    }

    private String mask(String value) {
        String text = safe(value);
        if (text.isEmpty()) {
            return "";
        }
        if (text.length() <= 5) {
            return "****";
        }
        return text.substring(0, 3) + "****" + text.substring(text.length() - 2);
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private int intValue(Object value) {
        if (value == null) {
            return 0;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (Exception e) {
            return 0;
        }
    }
}
