package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.CampusContext;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.WecomAiBotAction;
import com.qiming.ai.entity.WecomAiBotAudit;
import com.qiming.ai.entity.WecomAiBotBindCode;
import com.qiming.ai.entity.WecomAiBotConfig;
import com.qiming.ai.entity.WecomAiBotConversation;
import com.qiming.ai.entity.WecomAiBotMessage;
import com.qiming.ai.mapper.CampusMapper;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.WecomAiBotActionMapper;
import com.qiming.ai.mapper.WecomAiBotAuditMapper;
import com.qiming.ai.mapper.WecomAiBotBindCodeMapper;
import com.qiming.ai.mapper.WecomAiBotConfigMapper;
import com.qiming.ai.mapper.WecomAiBotConversationMapper;
import com.qiming.ai.mapper.WecomAiBotMessageMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 企微 AI 助理：配置管理、连接状态、身份绑定、对话审计、统计与运行上下文
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WecomAiBotService {

    public static final String DEFAULT_BOT_NAME = "启明小助";
    public static final String DEFAULT_WELCOME = "你好，我是启明小助 👋\n"
            + "可以直接问我：\n"
            + "· 今天有哪些要跟进的线索/待办？\n"
            + "· 查一下某位学员的课时和最近反馈\n"
            + "· 今天有哪些企微未读/待认领会话？\n"
            + "· 退费政策 / 课程介绍 / 价格口径\n"
            + "写操作（建待办、记跟进）我会先给你确认卡片，确认后才执行。\n"
            + "输入 /help 查看更多指令。";

    public static final String STATUS_NOT_CONFIGURED = "NOT_CONFIGURED";
    public static final String STATUS_DISCONNECTED = "DISCONNECTED";
    public static final String STATUS_CONNECTED = "CONNECTED";
    public static final String STATUS_AUTH_FAILED = "AUTH_FAILED";
    public static final String STATUS_KICKED = "KICKED";
    public static final String STATUS_GATEWAY_DOWN = "GATEWAY_DOWN";

    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final WecomAiBotConfigMapper configMapper;
    private final WecomAiBotBindCodeMapper bindCodeMapper;
    private final WecomAiBotConversationMapper conversationMapper;
    private final WecomAiBotMessageMapper messageMapper;
    private final WecomAiBotActionMapper actionMapper;
    private final WecomAiBotAuditMapper auditMapper;
    private final SysUserMapper userMapper;
    private final CampusMapper campusMapper;
    private final OrgMapper orgMapper;
    private final ScopeService scopeService;
    private final PermissionService permissionService;
    private final FeatureService featureService;
    private final WecomAiBotCrypto crypto;
    private final WecomAiBotToolRegistry toolRegistry;
    private final WecomAiBotGatewayClient gatewayClient;
    private final ObjectMapper objectMapper;

    // ==================== 配置 ====================

    public WecomAiBotConfig find(Long orgId) {
        return configMapper.selectOne(new LambdaQueryWrapper<WecomAiBotConfig>()
                .eq(WecomAiBotConfig::getOrgId, orgId).last("limit 1"));
    }

    public WecomAiBotConfig ensureConfig(Long orgId, Long userId) {
        WecomAiBotConfig config = find(orgId);
        if (config != null) {
            return config;
        }
        config = new WecomAiBotConfig();
        config.setOrgId(orgId);
        config.setEnabled(0);
        config.setBotName(DEFAULT_BOT_NAME);
        config.setWelcomeMessage(DEFAULT_WELCOME);
        config.setDailyWriteLimit(30);
        config.setConfirmExpireMinutes(10);
        config.setStatus(STATUS_DISCONNECTED);
        config.setVersion(1);
        config.setCreatedBy(userId);
        config.setCreatedAt(LocalDateTime.now());
        config.setUpdatedAt(LocalDateTime.now());
        config.setGroupPolicyJson(writeJson(defaultGroupPolicy()));
        config.setPushConfigJson(writeJson(defaultPushConfig()));
        config.setSopJson("[]");
        try {
            configMapper.insert(config);
            return config;
        } catch (Exception e) {
            // 并发首次访问唯一键冲突：回读已有记录
            WecomAiBotConfig exists = find(orgId);
            return exists != null ? exists : config;
        }
    }

    public Map<String, Object> configView(Long orgId) {
        WecomAiBotConfig config = find(orgId);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("orgId", orgId);
        if (config == null) {
            view.put("enabled", false);
            view.put("botId", "");
            view.put("botIdMasked", "");
            view.put("botSecretConfigured", false);
            view.put("botName", DEFAULT_BOT_NAME);
            view.put("welcomeMessage", DEFAULT_WELCOME);
            view.put("systemPrompt", "");
            view.put("defaultCampusId", null);
            view.put("toolPermissions", defaultToolPermissions(orgId));
            view.put("toolPermissionsCustom", false);
            view.put("groupPolicy", defaultGroupPolicy());
            view.put("pushConfig", defaultPushConfig());
            view.put("sop", List.of());
            view.put("dailyWriteLimit", 30);
            view.put("confirmExpireMinutes", 10);
            view.put("status", STATUS_NOT_CONFIGURED);
            view.put("statusLabel", statusLabel(STATUS_NOT_CONFIGURED));
            view.put("lastConnectedAt", null);
            view.put("lastHeartbeatAt", null);
            view.put("lastError", null);
            view.put("gatewayVersion", null);
            view.put("version", 0);
            view.put("updatedAt", null);
            return view;
        }
        boolean secretConfigured = config.getBotSecretEnc() != null && !config.getBotSecretEnc().isBlank();
        String displayStatus = displayStatus(config);
        view.put("enabled", config.getEnabled() != null && config.getEnabled() == 1);
        view.put("botId", config.getBotId() == null ? "" : config.getBotId());
        view.put("botIdMasked", WecomAiBotCrypto.maskId(config.getBotId()));
        view.put("botSecretConfigured", secretConfigured);
        view.put("botName", notBlank(config.getBotName()) ? config.getBotName() : DEFAULT_BOT_NAME);
        view.put("welcomeMessage", notBlank(config.getWelcomeMessage()) ? config.getWelcomeMessage() : DEFAULT_WELCOME);
        view.put("systemPrompt", config.getSystemPrompt() == null ? "" : config.getSystemPrompt());
        view.put("defaultCampusId", config.getDefaultCampusId());
        Map<String, List<String>> permissions = configuredToolPermissions(orgId, config);
        view.put("toolPermissions", permissions);
        view.put("toolPermissionsCustom", notBlank(config.getToolPermissionsJson()));
        view.put("groupPolicy", parseGroupPolicy(config.getGroupPolicyJson()));
        view.put("pushConfig", parsePushConfig(config.getPushConfigJson()));
        view.put("sop", parseSop(config.getSopJson()));
        view.put("dailyWriteLimit", config.getDailyWriteLimit() == null ? 30 : config.getDailyWriteLimit());
        view.put("confirmExpireMinutes", config.getConfirmExpireMinutes() == null ? 10 : config.getConfirmExpireMinutes());
        view.put("status", displayStatus);
        view.put("statusLabel", statusLabel(displayStatus));
        view.put("lastConnectedAt", format(config.getLastConnectedAt()));
        view.put("lastHeartbeatAt", format(config.getLastHeartbeatAt()));
        view.put("lastError", config.getLastError());
        view.put("gatewayVersion", config.getGatewayVersion());
        view.put("version", config.getVersion() == null ? 1 : config.getVersion());
        view.put("updatedAt", format(config.getUpdatedAt()));
        return view;
    }

    public Map<String, Object> saveConfig(Long orgId, Long userId, String actorName, Map<String, Object> body, String ip) {
        if (body == null) {
            throw new BizException(400, "配置内容不能为空");
        }
        WecomAiBotConfig config = ensureConfig(orgId, userId);
        boolean enabled = boolValue(body.get("enabled"), config.getEnabled() != null && config.getEnabled() == 1);
        String botId = text(body.get("botId"));
        if (botId != null && botId.length() > 128) {
            throw new BizException(400, "Bot ID 最长 128 个字符");
        }
        if (botId != null && !botId.matches("^[A-Za-z0-9_\\-]+$")) {
            throw new BizException(400, "Bot ID 只能包含字母、数字、下划线和短横线");
        }
        String secretInput = text(body.get("botSecret"));
        boolean clearSecret = boolValue(body.get("clearSecret"), false);
        String secretEnc = config.getBotSecretEnc();
        if (clearSecret) {
            secretEnc = null;
        } else if (secretInput != null && !secretInput.isBlank() && !secretInput.contains("****")) {
            if (secretInput.length() < 8 || secretInput.length() > 256) {
                throw new BizException(400, "Bot Secret 长度需在 8~256 个字符之间");
            }
            secretEnc = crypto.encrypt(secretInput.trim());
        }
        if (enabled) {
            if (botId == null || botId.isBlank()) {
                throw new BizException(400, "启用机器人前请填写 Bot ID");
            }
            if (secretEnc == null || secretEnc.isBlank()) {
                throw new BizException(400, "启用机器人前请填写 Bot Secret");
            }
        }
        config.setEnabled(enabled ? 1 : 0);
        config.setBotId(botId == null ? "" : botId);
        config.setBotSecretEnc(secretEnc);
        String botName = text(body.get("botName"));
        config.setBotName(botName == null || botName.isBlank() ? DEFAULT_BOT_NAME : cut(botName, 64));
        String welcome = text(body.get("welcomeMessage"));
        config.setWelcomeMessage(welcome == null || welcome.isBlank() ? DEFAULT_WELCOME : cut(welcome, 1000));
        String systemPrompt = text(body.get("systemPrompt"));
        config.setSystemPrompt(systemPrompt == null ? "" : cut(systemPrompt, 2000));
        Long campusId = longValue(body.get("defaultCampusId"));
        if (campusId != null) {
            Campus campus = campusMapper.selectById(campusId);
            if (campus == null || !Objects.equals(campus.getOrgId(), orgId)) {
                throw new BizException(400, "默认校区不存在");
            }
        }
        config.setDefaultCampusId(campusId);
        if (body.get("toolPermissions") instanceof Map<?, ?> rawPerms) {
            Map<String, List<String>> normalized = normalizeToolPermissions(orgId, rawPerms);
            config.setToolPermissionsJson(writeJson(Map.of("roles", normalized)));
        } else if (body.containsKey("toolPermissions")) {
            config.setToolPermissionsJson(null);
        }
        if (body.get("groupPolicy") instanceof Map<?, ?> rawGroup) {
            config.setGroupPolicyJson(writeJson(normalizeGroupPolicy(rawGroup)));
        }
        if (body.get("pushConfig") instanceof Map<?, ?> rawPush) {
            config.setPushConfigJson(writeJson(normalizePushConfig(rawPush)));
        }
        if (body.get("sop") instanceof List<?> rawSop) {
            config.setSopJson(writeJson(normalizeSop(rawSop)));
        }
        if (body.get("dailyWriteLimit") != null) {
            int limit = intValue(body.get("dailyWriteLimit"), 30);
            if (limit < 1 || limit > 500) {
                throw new BizException(400, "每人每日写操作上限需在 1~500 之间");
            }
            config.setDailyWriteLimit(limit);
        }
        if (body.get("confirmExpireMinutes") != null) {
            int minutes = intValue(body.get("confirmExpireMinutes"), 10);
            if (minutes < 1 || minutes > 120) {
                throw new BizException(400, "确认卡有效期需在 1~120 分钟之间");
            }
            config.setConfirmExpireMinutes(minutes);
        }
        if (enabled) {
            String current = displayStatus(config);
            if (STATUS_NOT_CONFIGURED.equals(current)) {
                config.setStatus(STATUS_DISCONNECTED);
            }
        } else {
            config.setStatus(STATUS_DISCONNECTED);
        }
        config.setVersion((config.getVersion() == null ? 1 : config.getVersion()) + 1);
        config.setUpdatedAt(LocalDateTime.now());
        configMapper.updateById(config);

        audit(orgId, userId, actorName, "CONFIG_SAVE", "config", String.valueOf(config.getId()),
                "enabled=" + enabled + ", botId=" + WecomAiBotCrypto.maskId(config.getBotId()) + ", version=" + config.getVersion(), ip);
        boolean reloaded = gatewayClient.reload(orgId);
        if (!reloaded && enabled) {
            config.setStatus(STATUS_GATEWAY_DOWN);
            config.setLastError("配置已保存，但网关暂不可用，网关恢复后会自动拉取最新配置");
            config.setUpdatedAt(LocalDateTime.now());
            configMapper.updateById(config);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("config", configView(orgId));
        result.put("reloaded", reloaded);
        return result;
    }

    public Map<String, Object> test(Long orgId) {
        WecomAiBotConfig config = find(orgId);
        Map<String, Object> result = new LinkedHashMap<>();
        if (config == null || !notBlank(config.getBotId()) || !notBlank(config.getBotSecretEnc())) {
            result.put("gatewayOk", false);
            result.put("connected", false);
            result.put("status", STATUS_NOT_CONFIGURED);
            result.put("statusLabel", statusLabel(STATUS_NOT_CONFIGURED));
            result.put("message", "尚未填写 Bot ID 与 Bot Secret");
            return result;
        }
        Map<String, Object> health = gatewayClient.healthz();
        boolean gatewayOk = Boolean.TRUE.equals(health.get("gatewayOk"));
        result.put("gatewayOk", gatewayOk);
        if (!gatewayOk) {
            result.put("connected", false);
            result.put("status", STATUS_GATEWAY_DOWN);
            result.put("statusLabel", statusLabel(STATUS_GATEWAY_DOWN));
            result.put("message", health.getOrDefault("message", "网关不可用，请确认 qiming-bot-gateway 服务已启动"));
            return result;
        }
        Map<String, Object> bot = null;
        if (health.get("bots") instanceof List<?> bots) {
            for (Object item : bots) {
                if (item instanceof Map<?, ?> map) {
                    Object itemOrg = map.get("orgId");
                    if (itemOrg != null && String.valueOf(itemOrg).equals(String.valueOf(orgId))) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> cast = (Map<String, Object>) map;
                        bot = cast;
                        break;
                    }
                }
            }
        }
        if (bot == null) {
            result.put("connected", false);
            result.put("status", config.getEnabled() != null && config.getEnabled() == 1 ? STATUS_DISCONNECTED : STATUS_DISCONNECTED);
            result.put("statusLabel", statusLabel(STATUS_DISCONNECTED));
            result.put("message", "网关在线，但该机构机器人尚未建立长连接；保存配置后网关会在 15 秒内自动连接");
            return result;
        }
        String status = String.valueOf(bot.getOrDefault("status", STATUS_DISCONNECTED));
        result.put("connected", Boolean.TRUE.equals(bot.get("connected")));
        result.put("status", status);
        result.put("statusLabel", statusLabel(status));
        result.put("lastHeartbeatAt", bot.get("lastHeartbeatAt"));
        result.put("lastConnectedAt", bot.get("lastConnectedAt"));
        result.put("error", bot.get("error"));
        result.put("message", Boolean.TRUE.equals(bot.get("connected")) ? "机器人长连接正常" : "机器人未连接：" + bot.getOrDefault("error", statusLabel(status)));
        return result;
    }

    public Map<String, Object> reload(Long orgId) {
        boolean ok = gatewayClient.reload(orgId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", ok);
        result.put("message", ok ? "已通知网关重载配置" : "网关不可用，网关恢复后会自动拉取最新配置");
        return result;
    }

    public void heartbeat(Long orgId, Map<String, Object> body) {
        WecomAiBotConfig config = find(orgId);
        if (config == null || body == null) {
            return;
        }
        LambdaUpdateWrapper<WecomAiBotConfig> update = new LambdaUpdateWrapper<WecomAiBotConfig>()
                .eq(WecomAiBotConfig::getId, config.getId())
                .set(WecomAiBotConfig::getLastHeartbeatAt, LocalDateTime.now())
                .set(WecomAiBotConfig::getUpdatedAt, LocalDateTime.now());
        String status = text(body.get("status"));
        if (status != null && !status.isBlank()) {
            update.set(WecomAiBotConfig::getStatus, status.toUpperCase());
        }
        String error = text(body.get("error"));
        update.set(WecomAiBotConfig::getLastError, error == null ? null : cut(error, 300));
        String version = text(body.get("gatewayVersion"));
        if (version != null) {
            update.set(WecomAiBotConfig::getGatewayVersion, cut(version, 64));
        }
        if (STATUS_CONNECTED.equalsIgnoreCase(status)) {
            update.set(WecomAiBotConfig::getLastConnectedAt, LocalDateTime.now());
        }
        configMapper.update(null, update);
    }

    // ==================== 概览 / 绑定 ====================

    public Map<String, Object> overview(Long orgId, Long userId) {
        boolean featureEnabled = featureService.flags(orgId).getOrDefault("wecom_ai_bot", true);
        boolean canManage = scopeService.canManageWecom();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("featureEnabled", featureEnabled);
        result.put("canManage", canManage);
        result.put("config", canManage ? configView(orgId) : null);
        result.put("myBinding", myBinding(orgId, userId));
        result.put("toolCatalog", canManage ? toolRegistry.catalog() : List.of());
        result.put("roleOptions", canManage ? roleOptions(orgId) : List.of());
        result.put("campuses", campuses(orgId));
        result.put("commands", commandHelp());
        return result;
    }

    public Map<String, Object> myBinding(Long orgId, Long userId) {
        SysUser user = userMapper.selectById(userId);
        Map<String, Object> view = new LinkedHashMap<>();
        if (user == null) {
            return view;
        }
        view.put("userId", user.getId());
        view.put("name", user.getName());
        view.put("role", user.getRole());
        view.put("roleLabel", permissionService.labelFor(orgId, user.getRole()));
        view.put("campusName", campusName(orgId, user.getCampusId()));
        view.put("wecomUserId", user.getWecomUserId());
        view.put("bound", notBlank(user.getWecomUserId()));
        view.put("status", user.getStatus());
        WecomAiBotConfig config = find(orgId);
        view.put("botName", config != null && notBlank(config.getBotName()) ? config.getBotName() : DEFAULT_BOT_NAME);
        view.put("botStatus", config == null ? STATUS_NOT_CONFIGURED : displayStatus(config));
        view.put("botStatusLabel", statusLabel(config == null ? STATUS_NOT_CONFIGURED : displayStatus(config)));
        view.put("activeCodes", activeCodes(orgId, userId));
        List<WecomAiBotMessage> recent = messageMapper.selectList(new LambdaQueryWrapper<WecomAiBotMessage>()
                .eq(WecomAiBotMessage::getOrgId, orgId).eq(WecomAiBotMessage::getUserId, userId)
                .orderByDesc(WecomAiBotMessage::getId).last("limit 6"));
        view.put("recentMessages", recent.stream().map(m -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("direction", m.getDirection());
            item.put("content", cut(m.getContent(), 120));
            item.put("createdAt", format(m.getCreatedAt()));
            item.put("status", m.getStatus());
            return item;
        }).toList());
        return view;
    }

    public List<Map<String, Object>> commandHelp() {
        List<Map<String, Object>> list = new ArrayList<>();
        list.add(Map.of("command", "/help", "desc", "查看使用指南与示例"));
        list.add(Map.of("command", "/bind 123456", "desc", "绑定启明AI账号（配对码 10 分钟有效）"));
        list.add(Map.of("command", "/me", "desc", "查看当前绑定的员工、角色、校区"));
        list.add(Map.of("command", "/unbind", "desc", "解除当前企业微信绑定"));
        list.add(Map.of("command", "/todo 明天 10:00 给乐乐妈妈回访", "desc", "快速创建待办（先出确认卡）"));
        list.add(Map.of("command", "/reset", "desc", "清空当前对话上下文"));
        return list;
    }

    public List<Map<String, Object>> activeCodes(Long orgId, Long userId) {
        List<WecomAiBotBindCode> codes = bindCodeMapper.selectList(new LambdaQueryWrapper<WecomAiBotBindCode>()
                .eq(WecomAiBotBindCode::getOrgId, orgId).eq(WecomAiBotBindCode::getUserId, userId)
                .isNull(WecomAiBotBindCode::getUsedAt)
                .gt(WecomAiBotBindCode::getExpiresAt, LocalDateTime.now())
                .orderByDesc(WecomAiBotBindCode::getId).last("limit 3"));
        return codes.stream().map(c -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", c.getId());
            m.put("code", c.getCode());
            m.put("expiresAt", format(c.getExpiresAt()));
            return m;
        }).toList();
    }

    public Map<String, Object> generateBindCode(Long orgId, Long targetUserId, Long operatorId, String operatorName, String ip) {
        SysUser user = userMapper.selectById(targetUserId);
        if (user == null || !Objects.equals(user.getOrgId(), orgId)) {
            throw new BizException(404, "员工不存在");
        }
        if ("PARENT".equals(user.getRole())) {
            throw new BizException(400, "家长账号不使用内部助理");
        }
        if (!"ACTIVE".equalsIgnoreCase(user.getStatus())) {
            throw new BizException(400, "该员工账号已停用，无法绑定");
        }
        if (notBlank(user.getWecomUserId())) {
            throw new BizException(409, "该员工已绑定企业微信账号（" + WecomAiBotCrypto.maskId(user.getWecomUserId()) + "），如需重新绑定请先解绑");
        }
        // 同一员工只保留一个有效配对码
        bindCodeMapper.update(null, new LambdaUpdateWrapper<WecomAiBotBindCode>()
                .eq(WecomAiBotBindCode::getOrgId, orgId)
                .eq(WecomAiBotBindCode::getUserId, targetUserId)
                .isNull(WecomAiBotBindCode::getUsedAt)
                .set(WecomAiBotBindCode::getUsedAt, LocalDateTime.now()));
        String code = null;
        for (int i = 0; i < 10; i++) {
            String candidate = String.format("%06d", RANDOM.nextInt(1_000_000));
            Long exists = bindCodeMapper.selectCount(new LambdaQueryWrapper<WecomAiBotBindCode>()
                    .eq(WecomAiBotBindCode::getOrgId, orgId).eq(WecomAiBotBindCode::getCode, candidate)
                    .isNull(WecomAiBotBindCode::getUsedAt).gt(WecomAiBotBindCode::getExpiresAt, LocalDateTime.now()));
            if (exists == null || exists == 0) {
                code = candidate;
                break;
            }
        }
        if (code == null) {
            throw new BizException(500, "配对码生成失败，请稍后重试");
        }
        WecomAiBotBindCode record = new WecomAiBotBindCode();
        record.setOrgId(orgId);
        record.setUserId(targetUserId);
        record.setCode(code);
        record.setExpiresAt(LocalDateTime.now().plusMinutes(10));
        record.setAttempts(0);
        record.setCreatedBy(operatorId);
        record.setCreatedAt(LocalDateTime.now());
        bindCodeMapper.insert(record);
        audit(orgId, operatorId, operatorName, "BIND_CODE_CREATE", "user", String.valueOf(targetUserId),
                "配对码已生成（10 分钟有效）", ip);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("userId", targetUserId);
        result.put("userName", user.getName());
        result.put("code", code);
        result.put("expiresAt", format(record.getExpiresAt()));
        result.put("expiresInSeconds", 600);
        return result;
    }

    /**
     * 企微里发送 /bind 123456 的绑定处理
     */
    public Map<String, Object> bindWithCode(Long orgId, String wecomUserId, String code) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", false);
        if (!notBlank(code) || !code.trim().matches("^\\d{6}$")) {
            result.put("message", "配对码格式不正确，请发送：/bind 6位数字配对码");
            return result;
        }
        String trimmed = code.trim();
        WecomAiBotBindCode record = bindCodeMapper.selectOne(new LambdaQueryWrapper<WecomAiBotBindCode>()
                .eq(WecomAiBotBindCode::getOrgId, orgId).eq(WecomAiBotBindCode::getCode, trimmed)
                .isNull(WecomAiBotBindCode::getUsedAt)
                .orderByDesc(WecomAiBotBindCode::getId).last("limit 1"));
        if (record == null) {
            // 未命中：把该员工/该机构最近一个有效配对码的错误次数 +1，超过 5 次自动失效
            WecomAiBotBindCode latest = bindCodeMapper.selectOne(new LambdaQueryWrapper<WecomAiBotBindCode>()
                    .eq(WecomAiBotBindCode::getOrgId, orgId).isNull(WecomAiBotBindCode::getUsedAt)
                    .gt(WecomAiBotBindCode::getExpiresAt, LocalDateTime.now())
                    .orderByDesc(WecomAiBotBindCode::getId).last("limit 1"));
            if (latest != null) {
                int attempts = (latest.getAttempts() == null ? 0 : latest.getAttempts()) + 1;
                latest.setAttempts(attempts);
                if (attempts >= 5) {
                    latest.setUsedAt(LocalDateTime.now());
                    result.put("message", "配对码错误次数过多已失效，请在启明AI重新生成配对码");
                } else {
                    result.put("message", "配对码不正确，还可尝试 " + (5 - attempts) + " 次");
                }
                bindCodeMapper.updateById(latest);
            } else {
                result.put("message", "配对码无效或已过期，请在启明AI「企微 AI 助理 → 我的绑定」重新生成");
            }
            return result;
        }
        if (record.getExpiresAt() == null || record.getExpiresAt().isBefore(LocalDateTime.now())) {
            record.setUsedAt(LocalDateTime.now());
            bindCodeMapper.updateById(record);
            result.put("message", "配对码已过期（有效期 10 分钟），请在启明AI重新生成");
            return result;
        }
        if (record.getAttempts() != null && record.getAttempts() >= 5) {
            result.put("message", "配对码错误次数过多已失效，请重新生成");
            return result;
        }
        SysUser user = userMapper.selectById(record.getUserId());
        if (user == null || !Objects.equals(user.getOrgId(), orgId)) {
            result.put("message", "配对码对应的员工不存在，请联系管理员");
            return result;
        }
        if ("PARENT".equals(user.getRole())) {
            result.put("message", "家长账号不使用内部助理");
            return result;
        }
        if (!"ACTIVE".equalsIgnoreCase(user.getStatus())) {
            result.put("message", "当前账号已停用或不在职，暂时无法绑定");
            return result;
        }
        SysUser occupied = findRawByWecomUserId(orgId, wecomUserId);
        if (occupied != null && !Objects.equals(occupied.getId(), user.getId())) {
            result.put("message", "该企业微信账号已绑定其他员工（" + occupied.getName() + "），请联系校长在后台先解绑");
            return result;
        }
        if (notBlank(user.getWecomUserId()) && !user.getWecomUserId().equals(wecomUserId)) {
            result.put("message", "该员工已绑定其他企业微信账号，请联系校长在后台解绑后再试");
            return result;
        }
        user.setWecomUserId(wecomUserId);
        userMapper.updateById(user);
        record.setUsedAt(LocalDateTime.now());
        bindCodeMapper.updateById(record);
        audit(orgId, user.getId(), user.getName(), "BIND", "user", String.valueOf(user.getId()),
                "wecom_userid=" + WecomAiBotCrypto.maskId(wecomUserId), null);
        result.put("ok", true);
        result.put("user", user);
        result.put("message", "绑定成功：" + user.getName() + "（" + permissionService.labelFor(orgId, user.getRole())
                + (notBlank(campusName(orgId, user.getCampusId())) ? " · " + campusName(orgId, user.getCampusId()) : "") + "）");
        return result;
    }

    public Map<String, Object> unbindByWecom(Long orgId, String wecomUserId) {
        SysUser user = findRawByWecomUserId(orgId, wecomUserId);
        Map<String, Object> result = new LinkedHashMap<>();
        if (user == null) {
            result.put("ok", false);
            result.put("message", "当前企业微信账号尚未绑定启明AI账号");
            return result;
        }
        user.setWecomUserId(null);
        userMapper.updateById(user);
        audit(orgId, user.getId(), user.getName(), "UNBIND", "user", String.valueOf(user.getId()), "员工自助解绑", null);
        result.put("ok", true);
        result.put("message", "已解除绑定：" + user.getName() + "。重新绑定请发送 /bind 配对码");
        return result;
    }

    public void adminUnbind(Long orgId, Long targetUserId, Long operatorId, String operatorName, String ip) {
        SysUser user = userMapper.selectById(targetUserId);
        if (user == null || !Objects.equals(user.getOrgId(), orgId)) {
            throw new BizException(404, "员工不存在");
        }
        user.setWecomUserId(null);
        userMapper.updateById(user);
        audit(orgId, operatorId, operatorName, "UNBIND", "user", String.valueOf(targetUserId),
                "管理员解绑（原 " + WecomAiBotCrypto.maskId(user.getWecomUserId()) + "）", ip);
    }

    public SysUser findRawByWecomUserId(Long orgId, String wecomUserId) {
        if (!notBlank(wecomUserId)) {
            return null;
        }
        return userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId).eq(SysUser::getWecomUserId, wecomUserId)
                .ne(SysUser::getRole, "PARENT").last("limit 1"));
    }

    /**
     * 自动匹配：org_id + wecom_userid + ACTIVE + 非 PARENT；多条视为冲突要求管理员修正
     */
    public SysUser resolveBotUser(Long orgId, String wecomUserId) {
        if (!notBlank(wecomUserId)) {
            return null;
        }
        List<SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId).eq(SysUser::getWecomUserId, wecomUserId));
        users.removeIf(u -> "PARENT".equals(u.getRole()));
        if (users.isEmpty()) {
            return null;
        }
        if (users.size() > 1) {
            throw new BizException(409, "该企业微信账号匹配到多名员工，请联系管理员在「角色与员工」中修正");
        }
        return users.get(0);
    }

    public Map<String, Object> listBindings(Long orgId, String keyword, String role, int page, int size) {
        LambdaQueryWrapper<SysUser> query = new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .ne(SysUser::getRole, "PARENT")
                .ne(SysUser::getRole, "PLATFORM_ADMIN");
        if (role != null && !role.isBlank()) {
            query.eq(SysUser::getRole, role.toUpperCase());
        }
        if (keyword != null && !keyword.isBlank()) {
            query.and(w -> w.like(SysUser::getName, keyword).or().like(SysUser::getUsername, keyword)
                    .or().like(SysUser::getPhone, keyword));
        }
        long total = count(userMapper.selectCount(query));
        int pageNo = Math.max(1, page);
        int pageSize = Math.min(100, Math.max(1, size));
        List<SysUser> users = userMapper.selectList(query.orderByAsc(SysUser::getId)
                .last("limit " + pageSize + " offset " + ((long) (pageNo - 1) * pageSize)));
        Map<Long, String> campusNames = campuses(orgId).stream().collect(Collectors.toMap(
                m -> (Long) m.get("id"), m -> String.valueOf(m.get("name")), (a, b) -> a));
        Map<Long, LocalDateTime> lastActive = new LinkedHashMap<>();
        for (WecomAiBotConversation c : conversationMapper.selectList(new LambdaQueryWrapper<WecomAiBotConversation>()
                .eq(WecomAiBotConversation::getOrgId, orgId))) {
            if (c.getUserId() != null && c.getLastMessageAt() != null) {
                lastActive.merge(c.getUserId(), c.getLastMessageAt(), (a, b) -> a.isAfter(b) ? a : b);
            }
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (SysUser user : users) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("userId", user.getId());
            item.put("name", user.getName());
            item.put("role", user.getRole());
            item.put("roleLabel", permissionService.labelFor(orgId, user.getRole()));
            item.put("campusName", campusNames.getOrDefault(user.getCampusId(), ""));
            item.put("status", user.getStatus());
            item.put("wecomUserId", user.getWecomUserId());
            item.put("bound", notBlank(user.getWecomUserId()));
            item.put("bindType", notBlank(user.getWecomUserId()) ? "BOUND" : "NONE");
            item.put("lastMessageAt", lastActive.get(user.getId()) == null ? null : format(lastActive.get(user.getId())));
            items.add(item);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("page", pageNo);
        result.put("size", pageSize);
        result.put("items", items);
        long boundCount = count(userMapper.selectCount(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId).ne(SysUser::getRole, "PARENT").ne(SysUser::getRole, "PLATFORM_ADMIN")
                .isNotNull(SysUser::getWecomUserId).ne(SysUser::getWecomUserId, "")));
        result.put("boundCount", boundCount);
        return result;
    }

    // ==================== 审计 / 统计 ====================

    public void audit(Long orgId, Long userId, String actorName, String action, String targetType,
                      String targetId, String detail, String ip) {
        try {
            WecomAiBotAudit audit = new WecomAiBotAudit();
            audit.setOrgId(orgId);
            audit.setUserId(userId);
            audit.setActorName(actorName);
            audit.setAction(action);
            audit.setTargetType(targetType);
            audit.setTargetId(targetId);
            audit.setDetailJson(detail);
            audit.setIp(ip);
            audit.setCreatedAt(LocalDateTime.now());
            auditMapper.insert(audit);
        } catch (Exception e) {
            log.warn("bot audit failed: {}", e.getMessage());
        }
    }

    public Map<String, Object> messages(Long orgId, String userId, String role, String chatType, String date,
                                        Boolean onlyFailed, Boolean onlyWrite, int page, int size) {
        LambdaQueryWrapper<WecomAiBotMessage> query = new LambdaQueryWrapper<WecomAiBotMessage>()
                .eq(WecomAiBotMessage::getOrgId, orgId);
        if (userId != null && !userId.isBlank()) {
            try {
                query.eq(WecomAiBotMessage::getUserId, Long.parseLong(userId.trim()));
            } catch (NumberFormatException ignored) {
                query.eq(WecomAiBotMessage::getWecomUserid, userId.trim());
            }
        }
        if (role != null && !role.isBlank()) {
            List<Long> ids = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                            .eq(SysUser::getOrgId, orgId).eq(SysUser::getRole, role.toUpperCase()))
                    .stream().map(SysUser::getId).toList();
            if (ids.isEmpty()) {
                Map<String, Object> empty = new LinkedHashMap<>();
                empty.put("total", 0);
                empty.put("page", Math.max(1, page));
                empty.put("size", Math.min(100, Math.max(1, size)));
                empty.put("items", List.of());
                return empty;
            }
            query.in(WecomAiBotMessage::getUserId, ids);
        }
        if (chatType != null && !chatType.isBlank()) {
            query.eq(WecomAiBotMessage::getChatType, chatType.trim().toLowerCase());
        }
        LocalDate day = parseDate(date);
        if (day != null) {
            query.ge(WecomAiBotMessage::getCreatedAt, day.atStartOfDay())
                    .lt(WecomAiBotMessage::getCreatedAt, day.plusDays(1).atStartOfDay());
        }
        if (Boolean.TRUE.equals(onlyFailed)) {
            query.eq(WecomAiBotMessage::getStatus, "FAILED");
        }
        if (Boolean.TRUE.equals(onlyWrite)) {
            query.like(WecomAiBotMessage::getToolCallsJson, "\"readOnly\":false");
        }
        long total = count(messageMapper.selectCount(query));
        int pageNo = Math.max(1, page);
        int pageSize = Math.min(100, Math.max(1, size));
        List<WecomAiBotMessage> rows = messageMapper.selectList(query.orderByDesc(WecomAiBotMessage::getId)
                .last("limit " + pageSize + " offset " + ((long) (pageNo - 1) * pageSize)));
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));
        List<Map<String, Object>> items = new ArrayList<>();
        for (WecomAiBotMessage m : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", m.getId());
            item.put("createdAt", format(m.getCreatedAt()));
            SysUser user = users.get(m.getUserId());
            item.put("userId", m.getUserId());
            item.put("userName", user == null ? "" : user.getName());
            item.put("role", user == null ? "" : user.getRole());
            item.put("roleLabel", user == null ? "" : permissionService.labelFor(orgId, user.getRole()));
            item.put("chatType", m.getChatType());
            item.put("direction", m.getDirection());
            item.put("msgType", m.getMsgType());
            item.put("content", cut(m.getContent(), 200));
            List<Map<String, Object>> toolCalls = parseToolCalls(m.getToolCallsJson());
            item.put("toolNames", toolCalls.stream().map(t -> String.valueOf(t.get("name"))).distinct().toList());
            item.put("writeAction", toolCalls.stream().anyMatch(t -> Boolean.FALSE.equals(t.get("readOnly"))));
            item.put("latencyMs", m.getLatencyMs());
            item.put("aiSource", m.getAiSource());
            item.put("feedback", m.getFeedback());
            item.put("status", m.getStatus());
            item.put("credits", m.getCredits());
            items.add(item);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("page", pageNo);
        result.put("size", pageSize);
        result.put("items", items);
        return result;
    }

    /**
     * 对话日志导出（脱敏 CSV，最多 2000 条，内容中的手机号已打码）
     */
    public String exportMessagesCsv(Long orgId, String userId, String role, String chatType, String date,
                                    Boolean onlyFailed, Boolean onlyWrite) {
        LambdaQueryWrapper<WecomAiBotMessage> query = new LambdaQueryWrapper<WecomAiBotMessage>()
                .eq(WecomAiBotMessage::getOrgId, orgId);
        if (userId != null && !userId.isBlank()) {
            try {
                query.eq(WecomAiBotMessage::getUserId, Long.parseLong(userId.trim()));
            } catch (NumberFormatException ignored) {
                query.eq(WecomAiBotMessage::getWecomUserid, userId.trim());
            }
        }
        if (role != null && !role.isBlank()) {
            List<Long> ids = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                            .eq(SysUser::getOrgId, orgId).eq(SysUser::getRole, role.toUpperCase()))
                    .stream().map(SysUser::getId).toList();
            if (ids.isEmpty()) {
                return "时间,员工,角色,会话类型,方向,内容,命中工具,耗时ms,AI来源,反馈,状态,错误\n";
            }
            query.in(WecomAiBotMessage::getUserId, ids);
        }
        if (chatType != null && !chatType.isBlank()) {
            query.eq(WecomAiBotMessage::getChatType, chatType.trim().toLowerCase());
        }
        LocalDate day = parseDate(date);
        if (day != null) {
            query.ge(WecomAiBotMessage::getCreatedAt, day.atStartOfDay())
                    .lt(WecomAiBotMessage::getCreatedAt, day.plusDays(1).atStartOfDay());
        }
        if (Boolean.TRUE.equals(onlyFailed)) {
            query.eq(WecomAiBotMessage::getStatus, "FAILED");
        }
        if (Boolean.TRUE.equals(onlyWrite)) {
            query.like(WecomAiBotMessage::getToolCallsJson, "\"readOnly\":false");
        }
        List<WecomAiBotMessage> rows = messageMapper.selectList(query.orderByDesc(WecomAiBotMessage::getId).last("limit 2000"));
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));
        StringBuilder sb = new StringBuilder("时间,员工,角色,会话类型,方向,内容,命中工具,耗时ms,AI来源,反馈,状态,错误\n");
        for (WecomAiBotMessage m : rows) {
            SysUser user = users.get(m.getUserId());
            String content = m.getContent() == null ? "" : m.getContent().replace("\r", " ").replace("\n", " ");
            if (content.length() > 500) {
                content = content.substring(0, 500);
            }
            String tools = parseToolCalls(m.getToolCallsJson()).stream()
                    .map(t -> String.valueOf(t.get("name"))).distinct().collect(Collectors.joining("|"));
            sb.append(csv(format(m.getCreatedAt()))).append(',')
                    .append(csv(user == null ? "" : user.getName())).append(',')
                    .append(csv(user == null ? "" : permissionService.labelFor(orgId, user.getRole()))).append(',')
                    .append(csv("group".equals(m.getChatType()) ? "群聊" : "单聊")).append(',')
                    .append(csv("IN".equals(m.getDirection()) ? "提问" : "回复")).append(',')
                    .append(csv(content)).append(',')
                    .append(csv(tools)).append(',')
                    .append(m.getLatencyMs() == null ? 0 : m.getLatencyMs()).append(',')
                    .append(csv(m.getAiSource() == null ? "" : m.getAiSource())).append(',')
                    .append(csv(m.getFeedback() == null ? "" : m.getFeedback())).append(',')
                    .append(csv(m.getStatus() == null ? "" : m.getStatus())).append(',')
                    .append(csv(m.getError() == null ? "" : m.getError())).append('\n');
        }
        return sb.toString();
    }

    private static String csv(String value) {
        String text = value == null ? "" : value;
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }

    public Map<String, Object> messageDetail(Long orgId, Long id) {
        WecomAiBotMessage m = messageMapper.selectById(id);
        if (m == null || !Objects.equals(m.getOrgId(), orgId)) {
            throw new BizException(404, "消息不存在");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        SysUser user = m.getUserId() == null ? null : userMapper.selectById(m.getUserId());
        result.put("id", m.getId());
        result.put("createdAt", format(m.getCreatedAt()));
        result.put("userName", user == null ? "" : user.getName());
        result.put("roleLabel", user == null ? "" : permissionService.labelFor(orgId, user.getRole()));
        result.put("chatType", m.getChatType());
        result.put("chatId", m.getChatId());
        result.put("direction", m.getDirection());
        result.put("msgType", m.getMsgType());
        result.put("content", m.getContent());
        result.put("toolCalls", parseToolCalls(m.getToolCallsJson()));
        result.put("aiSource", m.getAiSource());
        result.put("promptTokens", m.getPromptTokens());
        result.put("completionTokens", m.getCompletionTokens());
        result.put("credits", m.getCredits());
        result.put("latencyMs", m.getLatencyMs());
        result.put("status", m.getStatus());
        result.put("error", m.getError());
        result.put("feedback", m.getFeedback());
        if (m.getUserId() != null) {
            List<WecomAiBotAction> actions = actionMapper.selectList(new LambdaQueryWrapper<WecomAiBotAction>()
                            .eq(WecomAiBotAction::getOrgId, orgId).eq(WecomAiBotAction::getUserId, m.getUserId())
                            .orderByDesc(WecomAiBotAction::getId).last("limit 20")).stream()
                    // 只展示与该条回复同一时间窗口内产生的确认卡，避免旧消息详情里挂着最新动作
                    .filter(a -> m.getCreatedAt() == null || a.getCreatedAt() == null
                            || Math.abs(java.time.Duration.between(m.getCreatedAt(), a.getCreatedAt()).getSeconds()) <= 120)
                    .limit(5)
                    .toList();
            result.put("actions", actions.stream().map(a -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", a.getId());
                item.put("toolName", a.getToolName());
                item.put("previewText", a.getPreviewText());
                item.put("status", a.getStatus());
                item.put("resultJson", a.getResultJson());
                item.put("error", a.getError());
                item.put("createdAt", format(a.getCreatedAt()));
                item.put("executedAt", format(a.getExecutedAt()));
                return item;
            }).toList());
        }
        return result;
    }

    public Map<String, Object> stats(Long orgId) {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime since14 = LocalDate.now().minusDays(13).atStartOfDay();
        LocalDateTime since7 = LocalDate.now().minusDays(6).atStartOfDay();
        List<WecomAiBotMessage> msgs = messageMapper.selectList(new LambdaQueryWrapper<WecomAiBotMessage>()
                .eq(WecomAiBotMessage::getOrgId, orgId)
                .ge(WecomAiBotMessage::getCreatedAt, since14)
                .orderByAsc(WecomAiBotMessage::getId).last("limit 5000"));
        Set<Long> activeWeek = new LinkedHashSet<>();
        long conversations = 0;
        long failed = 0;
        long liked = 0;
        long disliked = 0;
        long toolCalls = 0;
        long toolSuccess = 0;
        long toolWrites = 0;
        long totalLatency = 0;
        long latencyCount = 0;
        List<Integer> latencies = new ArrayList<>();
        double credits = 0;
        Map<String, Long> toolCounts = new LinkedHashMap<>();
        Map<String, long[]> trend = new LinkedHashMap<>();
        Map<String, Set<Long>> trendUsers = new LinkedHashMap<>();
        for (int i = 13; i >= 0; i--) {
            String key = LocalDate.now().minusDays(i).toString();
            trend.put(key, new long[]{0, 0});
            trendUsers.put(key, new LinkedHashSet<>());
        }
        Map<Long, String> userRoles = new LinkedHashMap<>();
        for (WecomAiBotMessage m : msgs) {
            String day = m.getCreatedAt() == null ? null : m.getCreatedAt().toLocalDate().toString();
            if ("IN".equals(m.getDirection())) {
                // 斜杠指令（/help /bind /me /reset /todo）不计入对话数与活跃员工，避免统计口径虚高
                String text = m.getContent() == null ? "" : m.getContent().trim();
                boolean slashCommand = text.startsWith("/") || text.startsWith("／");
                if (!slashCommand) {
                    conversations++;
                    if (m.getCreatedAt() != null && !m.getCreatedAt().isBefore(since7) && m.getUserId() != null) {
                        activeWeek.add(m.getUserId());
                    }
                    if (day != null && trend.containsKey(day)) {
                        trend.get(day)[0]++;
                        if (m.getUserId() != null) {
                            trendUsers.get(day).add(m.getUserId());
                        }
                    }
                }
            } else if ("OUT".equals(m.getDirection())) {
                if ("FAILED".equals(m.getStatus())) {
                    failed++;
                }
                if ("LIKE".equals(m.getFeedback())) {
                    liked++;
                } else if ("DISLIKE".equals(m.getFeedback())) {
                    disliked++;
                }
                if (m.getLatencyMs() != null && m.getLatencyMs() > 0) {
                    totalLatency += m.getLatencyMs();
                    latencyCount++;
                    latencies.add(m.getLatencyMs());
                }
                if (m.getCredits() != null) {
                    credits += m.getCredits().doubleValue();
                }
            }
            for (Map<String, Object> call : parseToolCalls(m.getToolCallsJson())) {
                toolCalls++;
                if (Boolean.TRUE.equals(call.get("ok"))) {
                    toolSuccess++;
                }
                if (Boolean.FALSE.equals(call.get("readOnly"))) {
                    toolWrites++;
                }
                String name = String.valueOf(call.getOrDefault("name", "unknown"));
                toolCounts.merge(name, 1L, Long::sum);
            }
        }
        long actionsTotal = count(actionMapper.selectCount(new LambdaQueryWrapper<WecomAiBotAction>()
                .eq(WecomAiBotAction::getOrgId, orgId)));
        long actionsExecuted = count(actionMapper.selectCount(new LambdaQueryWrapper<WecomAiBotAction>()
                .eq(WecomAiBotAction::getOrgId, orgId).eq(WecomAiBotAction::getStatus, "EXECUTED")));
        long actionsFailed = count(actionMapper.selectCount(new LambdaQueryWrapper<WecomAiBotAction>()
                .eq(WecomAiBotAction::getOrgId, orgId).eq(WecomAiBotAction::getStatus, "FAILED")));

        latencies.sort(Integer::compareTo);
        long p90 = latencies.isEmpty() ? 0 : latencies.get((int) Math.min(latencies.size() - 1, Math.floor(latencies.size() * 0.9)));
        long outCount = msgs.stream().filter(m -> "OUT".equals(m.getDirection())).count();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("weekActiveUsers", activeWeek.size());
        result.put("conversations", conversations);
        result.put("toolCalls", toolCalls);
        result.put("toolSuccessRate", toolCalls == 0 ? 100 : Math.round(toolSuccess * 1000.0 / toolCalls) / 10.0);
        result.put("writeActions", actionsTotal);
        result.put("writeExecuted", actionsExecuted);
        result.put("writeFailed", actionsFailed);
        result.put("writeConfirmRate", actionsTotal == 0 ? 0 : Math.round(actionsExecuted * 1000.0 / actionsTotal) / 10.0);
        result.put("satisfaction", (liked + disliked) == 0 ? 0 : Math.round(liked * 1000.0 / (liked + disliked)) / 10.0);
        result.put("likeCount", liked);
        result.put("dislikeCount", disliked);
        result.put("avgLatencyMs", latencyCount == 0 ? 0 : totalLatency / latencyCount);
        result.put("p90LatencyMs", p90);
        result.put("credits", Math.round(credits * 100) / 100.0);
        result.put("failureRate", outCount == 0 ? 0 : Math.round(failed * 1000.0 / outCount) / 10.0);
        result.put("outCount", outCount);
        List<Map<String, Object>> trendList = new ArrayList<>();
        trend.forEach((day, vals) -> {
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", day);
            point.put("conversations", vals[0]);
            point.put("activeUsers", trendUsers.getOrDefault(day, Set.of()).size());
            trendList.add(point);
        });
        result.put("trend", trendList);
        result.put("toolTop", toolCounts.entrySet().stream()
                .sorted((a, b) -> Long.compare(b.getValue(), a.getValue()))
                .limit(10)
                .map(e -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("name", e.getKey());
                    item.put("count", e.getValue());
                    var tool = toolRegistry.find(e.getKey());
                    item.put("title", tool == null ? e.getKey() : tool.title());
                    return item;
                }).toList());
        // 角色分布
        Map<String, Long> roleCounts = new LinkedHashMap<>();
        if (!activeWeek.isEmpty()) {
            for (SysUser user : userMapper.selectBatchIds(activeWeek)) {
                userRoles.put(user.getId(), user.getRole());
            }
        } else {
            for (WecomAiBotMessage m : msgs) {
                if ("IN".equals(m.getDirection()) && m.getUserId() != null && !userRoles.containsKey(m.getUserId())) {
                    String text = m.getContent() == null ? "" : m.getContent().trim();
                    if (text.startsWith("/") || text.startsWith("／")) {
                        continue;
                    }
                    userRoles.put(m.getUserId(), null);
                }
            }
            if (!userRoles.isEmpty()) {
                for (SysUser user : userMapper.selectBatchIds(userRoles.keySet())) {
                    userRoles.put(user.getId(), user.getRole());
                }
            }
        }
        userRoles.values().stream().filter(Objects::nonNull).forEach(role -> roleCounts.merge(role, 1L, Long::sum));
        result.put("roleDistribution", roleCounts.entrySet().stream().map(e -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("role", e.getKey());
            item.put("label", permissionService.labelFor(orgId, e.getKey()));
            item.put("count", e.getValue());
            return item;
        }).toList());
        result.put("knowledgeGaps", knowledgeGaps(orgId));
        return result;
    }

    private List<Map<String, Object>> knowledgeGaps(Long orgId) {
        List<Map<String, Object>> gaps = new ArrayList<>();
        try {
            LocalDateTime since = LocalDate.now().minusDays(30).atStartOfDay();
            List<WecomAiBotMessage> outs = messageMapper.selectList(new LambdaQueryWrapper<WecomAiBotMessage>()
                    .eq(WecomAiBotMessage::getOrgId, orgId).eq(WecomAiBotMessage::getDirection, "OUT")
                    .ge(WecomAiBotMessage::getCreatedAt, since)
                    .and(w -> w.ne(WecomAiBotMessage::getAiSource, "MODEL")
                            .or().eq(WecomAiBotMessage::getFeedback, "DISLIKE")
                            .or().eq(WecomAiBotMessage::getStatus, "FAILED"))
                    .orderByDesc(WecomAiBotMessage::getId).last("limit 100"));
            if (outs.isEmpty()) {
                return gaps;
            }
            List<String> inIds = outs.stream().map(m -> m.getMsgId() == null ? "" : m.getMsgId().replaceFirst("^out:", ""))
                    .filter(s -> !s.isBlank()).distinct().toList();
            Map<String, String> questions = new LinkedHashMap<>();
            if (!inIds.isEmpty()) {
                for (WecomAiBotMessage in : messageMapper.selectList(new LambdaQueryWrapper<WecomAiBotMessage>()
                        .eq(WecomAiBotMessage::getOrgId, orgId).in(WecomAiBotMessage::getMsgId, inIds))) {
                    questions.put(in.getMsgId(), in.getContent());
                }
            }
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (WecomAiBotMessage out : outs) {
                String inId = out.getMsgId() == null ? "" : out.getMsgId().replaceFirst("^out:", "");
                String question = questions.getOrDefault(inId, "");
                if (question.isBlank()) {
                    continue;
                }
                // 斜杠指令（/help /bind 等）是模板回复，不属于知识缺口
                String trimmed = question.trim();
                if (trimmed.startsWith("/") || trimmed.startsWith("／")) {
                    continue;
                }
                String key = cut(question, 80);
                counts.merge(key, 1, Integer::sum);
            }
            counts.entrySet().stream().sorted((a, b) -> Integer.compare(b.getValue(), a.getValue())).limit(10)
                    .forEach(e -> {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("question", e.getKey());
                        item.put("count", e.getValue());
                        gaps.add(item);
                    });
        } catch (Exception e) {
            log.debug("knowledge gaps failed: {}", e.getMessage());
        }
        return gaps;
    }

    // ==================== 上下文 / 提示词辅助 ====================

    public <T> T runAs(Long orgId, SysUser user, Long campusId, Supplier<T> action) {
        LoginUser prev = UserContext.current();
        Long prevCampus = CampusContext.get();
        try {
            UserContext.set(new LoginUser(user.getId(), orgId, user.getName(), user.getRole()));
            CampusContext.set(campusId);
            return action.get();
        } finally {
            if (prev == null) {
                UserContext.clear();
            } else {
                UserContext.set(prev);
            }
            if (prevCampus == null) {
                CampusContext.clear();
            } else {
                CampusContext.set(prevCampus);
            }
        }
    }

    public Long effectiveCampusId(WecomAiBotConfig config, SysUser user) {
        boolean boss = "BOSS".equals(user.getRole()) || "PLATFORM_ADMIN".equals(user.getRole());
        if (boss) {
            return config == null ? null : config.getDefaultCampusId();
        }
        return user.getCampusId();
    }

    public String campusName(Long orgId, Long campusId) {
        if (campusId == null) {
            return "";
        }
        Campus campus = campusMapper.selectById(campusId);
        return campus == null || !Objects.equals(campus.getOrgId(), orgId) ? "" : campus.getName();
    }

    public String orgName(Long orgId) {
        Org org = orgMapper.selectById(orgId);
        return org == null ? "" : org.getName();
    }

    // ==================== 默认值与解析 ====================

    public List<Map<String, Object>> campuses(Long orgId) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Campus campus : campusMapper.selectList(new LambdaQueryWrapper<Campus>()
                .eq(Campus::getOrgId, orgId).orderByAsc(Campus::getSortNo).orderByAsc(Campus::getId))) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", campus.getId());
            item.put("name", campus.getName());
            item.put("status", campus.getStatus());
            list.add(item);
        }
        return list;
    }

    public List<Map<String, Object>> roleOptions(Long orgId) {
        List<Map<String, Object>> options = new ArrayList<>();
        try {
            Map<String, Object> matrix = permissionService.matrix(orgId);
            Object roles = matrix.get("roles");
            if (roles instanceof Map<?, ?> roleMap) {
                roleMap.forEach((k, v) -> {
                    String role = String.valueOf(k);
                    if ("PLATFORM_ADMIN".equals(role) || "PARENT".equals(role)) {
                        return;
                    }
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("role", role);
                    item.put("label", v instanceof Map<?, ?> m && m.get("label") != null
                            ? String.valueOf(m.get("label")) : permissionService.labelFor(orgId, role));
                    item.put("custom", v instanceof Map<?, ?> m && Boolean.TRUE.equals(m.get("custom")));
                    options.add(item);
                });
            }
        } catch (Exception e) {
            log.debug("role options failed: {}", e.getMessage());
        }
        if (options.isEmpty()) {
            for (String role : List.of("BOSS", "SALES", "TEACHER", "FINANCE")) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("role", role);
                item.put("label", permissionService.labelFor(orgId, role));
                item.put("custom", false);
                options.add(item);
            }
        }
        return options;
    }

    private Map<String, List<String>> defaultToolPermissions(Long orgId) {
        Map<String, List<String>> map = new LinkedHashMap<>();
        for (Map<String, Object> option : roleOptions(orgId)) {
            String role = String.valueOf(option.get("role"));
            map.put(role, toolRegistry.defaultToolsForRole(orgId, role));
        }
        return map;
    }

    private Map<String, List<String>> configuredToolPermissions(Long orgId, WecomAiBotConfig config) {
        Map<String, List<String>> stored = new LinkedHashMap<>();
        Map<String, Object> parsed = readMap(config.getToolPermissionsJson());
        if (parsed.get("roles") instanceof Map<?, ?> roles) {
            roles.forEach((k, v) -> {
                if (v instanceof List<?> list) {
                    stored.put(String.valueOf(k), list.stream().map(String::valueOf).toList());
                }
            });
        }
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (Map<String, Object> option : roleOptions(orgId)) {
            String role = String.valueOf(option.get("role"));
            result.put(role, stored.containsKey(role) ? stored.get(role) : toolRegistry.defaultToolsForRole(orgId, role));
        }
        // 保留已保存但当前不在角色列表里的角色配置
        stored.forEach((role, tools) -> result.putIfAbsent(role, tools));
        return result;
    }

    private Map<String, List<String>> normalizeToolPermissions(Long orgId, Map<?, ?> raw) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        Set<String> validNames = toolRegistry.all().stream().map(t -> t.name()).collect(Collectors.toSet());
        raw.forEach((k, v) -> {
            List<String> tools = new ArrayList<>();
            if (v instanceof List<?> list) {
                for (Object item : list) {
                    String name = String.valueOf(item);
                    if (validNames.contains(name) && !tools.contains(name)) {
                        tools.add(name);
                    }
                }
            }
            result.put(String.valueOf(k), tools);
        });
        // 未出现的角色补默认
        for (Map<String, Object> option : roleOptions(orgId)) {
            String role = String.valueOf(option.get("role"));
            result.putIfAbsent(role, toolRegistry.defaultToolsForRole(orgId, role));
        }
        return result;
    }

    public Map<String, Object> defaultGroupPolicy() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("allowGroup", true);
        map.put("summaryOnly", true);
        map.put("allowWrite", false);
        map.put("whitelist", List.of());
        map.put("sensitiveBossOnly", true);
        return map;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> parseGroupPolicy(String json) {
        Map<String, Object> defaults = defaultGroupPolicy();
        Map<String, Object> parsed = readMap(json);
        Map<String, Object> result = new LinkedHashMap<>(defaults);
        if (parsed.containsKey("allowGroup")) result.put("allowGroup", boolValue(parsed.get("allowGroup"), true));
        if (parsed.containsKey("summaryOnly")) result.put("summaryOnly", boolValue(parsed.get("summaryOnly"), true));
        if (parsed.containsKey("allowWrite")) result.put("allowWrite", boolValue(parsed.get("allowWrite"), false));
        if (parsed.containsKey("sensitiveBossOnly")) result.put("sensitiveBossOnly", boolValue(parsed.get("sensitiveBossOnly"), true));
        if (parsed.get("whitelist") instanceof List<?> list) {
            result.put("whitelist", list.stream().map(String::valueOf).filter(s -> !s.isBlank()).distinct().toList());
        }
        return result;
    }

    private Map<String, Object> normalizeGroupPolicy(Map<?, ?> raw) {
        Map<String, Object> parsed = new LinkedHashMap<>();
        raw.forEach((k, v) -> parsed.put(String.valueOf(k), v));
        return parseGroupPolicy(writeJson(parsed));
    }

    public Map<String, Object> defaultPushConfig() {
        Map<String, Object> morning = new LinkedHashMap<>();
        morning.put("enabled", true);
        morning.put("time", "08:30");
        morning.put("roles", List.of("BOSS"));
        morning.put("weekend", false);
        Map<String, Object> followup = new LinkedHashMap<>();
        followup.put("enabled", false);
        followup.put("time", "09:00");
        followup.put("roles", List.of("SALES", "TEACHER"));
        Map<String, Object> alerts = new LinkedHashMap<>();
        alerts.put("enabled", false);
        alerts.put("highRiskRenewal", true);
        alerts.put("qualityD", true);
        alerts.put("wecomUnclaimed", true);
        alerts.put("unclaimedMinutes", 30);
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("morningBrief", morning);
        map.put("dailyFollowup", followup);
        map.put("alerts", alerts);
        return map;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> parsePushConfig(String json) {
        Map<String, Object> defaults = defaultPushConfig();
        Map<String, Object> parsed = readMap(json);
        Map<String, Object> result = new LinkedHashMap<>();
        for (String key : List.of("morningBrief", "dailyFollowup", "alerts")) {
            Map<String, Object> base = new LinkedHashMap<>((Map<String, Object>) defaults.get(key));
            if (parsed.get(key) instanceof Map<?, ?> raw) {
                raw.forEach((k, v) -> base.put(String.valueOf(k), v));
            }
            result.put(key, base);
        }
        return result;
    }

    private Map<String, Object> normalizePushConfig(Map<?, ?> raw) {
        Map<String, Object> parsed = new LinkedHashMap<>();
        raw.forEach((k, v) -> parsed.put(String.valueOf(k), v));
        return parsePushConfig(writeJson(parsed));
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> parseSop(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<Map<String, Object>> list = objectMapper.readValue(json, new TypeReference<List<Map<String, Object>>>() {
            });
            return list == null ? List.of() : list;
        } catch (Exception e) {
            return List.of();
        }
    }

    private List<Map<String, Object>> normalizeSop(List<?> raw) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Object item : raw) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            String name = text(map.get("name"));
            String keywords = text(map.get("keywords"));
            String instruction = text(map.get("instruction"));
            if ((name == null || name.isBlank()) && (instruction == null || instruction.isBlank())) {
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", cut(name == null ? "" : name, 40));
            entry.put("keywords", cut(keywords == null ? "" : keywords, 200));
            entry.put("instruction", cut(instruction == null ? "" : instruction, 1000));
            list.add(entry);
            if (list.size() >= 30) {
                break;
            }
        }
        return list;
    }

    private String displayStatus(WecomAiBotConfig config) {
        if (config == null) {
            return STATUS_NOT_CONFIGURED;
        }
        if (!notBlank(config.getBotId()) || !notBlank(config.getBotSecretEnc())) {
            return STATUS_NOT_CONFIGURED;
        }
        if (config.getEnabled() == null || config.getEnabled() != 1) {
            return STATUS_DISCONNECTED;
        }
        String status = config.getStatus();
        if (!notBlank(status) || STATUS_NOT_CONFIGURED.equals(status)) {
            return STATUS_DISCONNECTED;
        }
        return status;
    }

    public static String statusLabel(String status) {
        if (status == null) {
            return "未配置";
        }
        return switch (status.toUpperCase()) {
            case STATUS_CONNECTED -> "在线";
            case STATUS_AUTH_FAILED -> "凭据错误";
            case STATUS_KICKED -> "被新连接顶下线";
            case STATUS_GATEWAY_DOWN -> "网关不可用";
            case STATUS_DISCONNECTED -> "已启用未连接";
            default -> "未配置";
        };
    }

    public List<Map<String, Object>> parseToolCalls(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<Map<String, Object>> list = objectMapper.readValue(json, new TypeReference<List<Map<String, Object>>>() {
            });
            return list == null ? List.of() : list;
        } catch (Exception e) {
            return List.of();
        }
    }

    public Map<String, Object> readMap(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    public String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : s;
    }

    private static boolean boolValue(Object value, boolean def) {
        if (value == null) {
            return def;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        String s = String.valueOf(value).trim();
        if ("true".equalsIgnoreCase(s) || "1".equals(s)) {
            return true;
        }
        if ("false".equalsIgnoreCase(s) || "0".equals(s)) {
            return false;
        }
        return def;
    }

    private static Long longValue(Object value) {
        if (value == null || String.valueOf(value).isBlank()) {
            return null;
        }
        if (value instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int intValue(Object value, int def) {
        Long v = longValue(value);
        return v == null ? def : v.intValue();
    }

    private static String cut(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static long count(Long value) {
        return value == null ? 0L : value;
    }

    private static String format(LocalDateTime time) {
        return time == null ? null : DT.format(time);
    }

    private static LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim().substring(0, Math.min(10, value.trim().length())));
        } catch (Exception e) {
            return null;
        }
    }
}
