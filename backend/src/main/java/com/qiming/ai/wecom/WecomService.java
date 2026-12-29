package com.qiming.ai.wecom;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.Course;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.LeadIntentLog;
import com.qiming.ai.entity.Material;
import com.qiming.ai.entity.MktChannel;
import com.qiming.ai.entity.MktChannelScan;
import com.qiming.ai.entity.MktGift;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.TrialInvite;
import com.qiming.ai.entity.WecomAiLink;
import com.qiming.ai.entity.WecomConfig;
import com.qiming.ai.entity.WecomConversation;
import com.qiming.ai.entity.WecomConversationUserState;
import com.qiming.ai.entity.WecomDepartment;
import com.qiming.ai.entity.WecomKf;
import com.qiming.ai.entity.WecomMessage;
import com.qiming.ai.mapper.CampusMapper;
import com.qiming.ai.mapper.CourseMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.LeadIntentLogMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.MaterialMapper;
import com.qiming.ai.mapper.MktChannelMapper;
import com.qiming.ai.mapper.MktChannelScanMapper;
import com.qiming.ai.mapper.MktGiftMapper;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.WecomAiLinkMapper;
import com.qiming.ai.mapper.WecomConfigMapper;
import com.qiming.ai.mapper.WecomConversationMapper;
import com.qiming.ai.mapper.WecomDepartmentMapper;
import com.qiming.ai.mapper.WecomKfMapper;
import com.qiming.ai.mapper.WecomMessageMapper;
import com.qiming.ai.service.SettingService;
import com.qiming.ai.service.ShopService;
import com.qiming.ai.service.TrialInviteService;
import com.qiming.ai.service.WecomOrgSyncService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
@Slf4j
@Service
@RequiredArgsConstructor
public class WecomService {

    private static final String API = "https://qyapi.weixin.qq.com/cgi-bin";
    /** 微信客服：家长每发一条消息后，同一客服账号最多连续发送 5 条消息 */
    private static final int WECOM_TURN_MESSAGE_LIMIT = 5;
    /** AI 自动回复每轮预留 1 条额度给人工回复或提醒推送，避免被 AI 用满 */
    private static final int AUTO_REPLY_RESERVE = 1;
    /** 企微接口限流：所有 POST 调用全局每秒最多 8 次，避免并发同步/发送触发 45009 */
    private static final int API_MAX_CALLS_PER_SECOND = 8;
    private final Object apiRateLock = new Object();
    private long apiWindowStart = 0L;
    private int apiWindowCount = 0;

    /** 会话状态：待回复 / AI 已回 / 已回复 */
    public static final String REPLY_PENDING = "PENDING";
    public static final String REPLY_AI = "AI_REPLIED";
    public static final String REPLY_DONE = "REPLIED";

    /** 微信客服版本：WECOM 联合版（企业微信内使用）/ STANDALONE 独立版（kf.weixin.qq.com） */
    public static final String MODE_WECOM = "WECOM";
    public static final String MODE_STANDALONE = "STANDALONE";
    /** 平台内转人工状态：AI 自动接待 / 待认领 / 人工接待中 / 人工已结束 */
    public static final String HANDOFF_AI = "AI";
    public static final String HANDOFF_QUEUED = "QUEUED";
    public static final String HANDOFF_HUMAN = "HUMAN";
    public static final String HANDOFF_CLOSED = "CLOSED";
    /** 可接待的员工角色：招生顾问、校长、老师 */
    private static final List<String> AGENT_ROLES = List.of("SALES", "BOSS", "TEACHER");
    /** 平台转人工自动分配策略：按当前人工接待中会话数最少（默认） / 轮询 */
    public static final String STRATEGY_LEAST_ACTIVE = "LEAST_ACTIVE";
    public static final String STRATEGY_ROUND_ROBIN = "ROUND_ROBIN";
    /** 机构接入方式：SELF 自营凭证 / PROVIDER 服务商代管（微信客服独立版服务商） */
    public static final String ACCESS_SELF = "SELF";
    public static final String ACCESS_PROVIDER = "PROVIDER";
    /** 历史企业主体数据标记（换主体/迁移前的旧会话） */
    public static final String SUBJECT_LEGACY = "LEGACY";
    /** 名片引导语默认模板：{staffName} 会替换为员工姓名 */
    private static final String DEFAULT_CARD_GUIDE_TEXT = "这边安排 {staffName} 老师的企业微信跟您对接，点下面名片或扫码添加就行～";
    /** 多坐席自动分配的串行锁：保证轮询游标与最少接待中统计在并发回调下不重复分配 */
    private final Object handoffAssignLock = new Object();

    private final WecomConfigMapper configMapper;
    private final WecomConversationMapper conversationMapper;
    private final WecomDepartmentMapper departmentMapper;
    private final WecomMessageMapper messageMapper;
    private final WecomKfMapper kfMapper;
    private final OrgMapper orgMapper;
    private final CourseMapper courseMapper;
    private final LeadMapper leadMapper;
    private final com.qiming.ai.mapper.StudentMapper studentMapper;
    private final EduClassMapper classMapper;
    private final CampusMapper campusMapper;
    private final MktGiftMapper giftMapper;
    private final MktChannelMapper channelMapper;
    private final MktChannelScanMapper channelScanMapper;
    private final LeadIntentLogMapper intentLogMapper;
    private final com.qiming.ai.service.CampusService campusService;
    private final ObjectMapper objectMapper;
    private final com.qiming.ai.ai.AiService aiService;
    private final com.qiming.ai.ai.KnowledgeService knowledgeService;
    private final com.qiming.ai.service.TodoService todoService;
    private final com.qiming.ai.service.QualityService qualityService;
    private final com.qiming.ai.service.ScriptService scriptService;
    private final com.qiming.ai.service.PromotionService promotionService;
    private final ScopeService scopeService;
    private final WecomReadService readService;
    private final WecomCustomerService wecomCustomerService;
    private final ObjectProvider<WecomOrgSyncService> orgSyncServiceProvider;
    private final ObjectProvider<WecomAccessCenterService> accessCenterProvider;
    private final WecomProviderTokenService providerTokenService;
    private final ShopService shopService;
    private final TrialInviteService trialInviteService;
    private final WecomAiLinkMapper aiLinkMapper;
    private final com.qiming.ai.mapper.WecomConversationReadMapper conversationReadMapper;
    private final com.qiming.ai.mapper.WecomConversationUserStateMapper conversationStateMapper;
    private final SysUserMapper userMapper;
    private final com.qiming.ai.mapper.WecomCustomerConfigMapper customerConfigMapper;
    private final MaterialMapper materialMapper;
    private final SettingService settingService;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final Map<String, CachedToken> tokenCache = new ConcurrentHashMap<>();
    /** 企微接待人员列表缓存：转人工分配前实时性要求高，TTL 60 秒，收到 servicer_status_change 事件立即失效 */
    private final Map<String, CachedServicers> servicerCache = new ConcurrentHashMap<>();
    private static final long SERVICER_CACHE_TTL_MILLIS = 60_000L;
    /** 链接卡片封面临时素材缓存：企微临时素材 3 天有效，这里按机构缓存 48 小时 */
    private final Map<Long, ThumbCache> linkThumbCache = new ConcurrentHashMap<>();
    /** 家长图片识别结果缓存：同一条图片消息在多轮自动回复中不重复调用视觉模型 */
    private final Map<String, String> imageDescCache = new ConcurrentHashMap<>();
    /** 同一会话自动回复串行化：避免企微回调重试与手动同步并发导致重复发消息/重复转接 */
    private final Object[] replyLocks = createLocks(64);
    /** 同一客服账号同步串行化：避免并发拉取到同一批消息重复入库 */
    private final Object[] syncLocks = createLocks(32);
    /** 企微回调异步同步线程池：先快速应答 success，避免企微 5 秒超时重试 */
    private final java.util.concurrent.ExecutorService callbackExecutor = java.util.concurrent.Executors.newFixedThreadPool(4, r -> {
        Thread thread = new Thread(r, "wecom-callback-sync");
        thread.setDaemon(true);
        return thread;
    });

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

    private record ThumbCache(String mediaId, LocalDateTime expireAt) {
    }

    private record CachedServicers(List<Map<String, Object>> items, long expireAt) {
    }

    /** 联合版自动分配结果：是否已处理、是否转为平台内人工、分配到的平台员工 id */
    private record WecomHandoffResult(boolean handled, boolean platformHandoff, Long agentId) {
        static WecomHandoffResult none() {
            return new WecomHandoffResult(false, false, null);
        }
    }

    private record ServicerCandidate(String wecomUserId, SysUser staff) {
    }

    private record ServiceStateInfo(int state, String servicerUserId) {
    }

    private record TransAttempt(boolean success, String msgCode, ServiceStateInfo stateAfter, String error) {
    }

    /** 每轮自动回复可发送条数预算 + 拟人化延迟上下文（家长消息长度、上一条回复长度） */
    private static final class ReplyBudget {
        private int remaining;
        private final String parentContext;
        private String lastReply;
        private int sentCount;

        ReplyBudget(int remaining, String parentContext) {
            this.remaining = Math.max(0, remaining);
            this.parentContext = parentContext == null ? "" : parentContext;
        }

        int remaining() {
            return remaining;
        }

        boolean take() {
            if (remaining <= 0) {
                return false;
            }
            remaining--;
            return true;
        }

        void refund() {
            remaining++;
        }

        String parentContext() {
            return parentContext;
        }

        String lastReply() {
            return lastReply;
        }

        int sentCount() {
            return sentCount;
        }

        void markSent(String reply) {
            lastReply = reply;
            sentCount++;
        }
    }

    @Value("${qiming.wecom.corp-id:}")
    private String defaultCorpId;
    @Value("${qiming.wecom.secret:}")
    private String defaultSecret;
    @Value("${qiming.wecom.open-kf-id:}")
    private String defaultOpenKfId;
    @Value("${qiming.wecom.token:}")
    private String defaultToken;
    @Value("${qiming.wecom.encoding-aes-key:}")
    private String defaultAesKey;
    @Value("${qiming.upload-dir:./uploads}")
    private String uploadDir;
    @Value("${qiming.public-base-url:https://www.doudouteng.com/qiming}")
    private String publicBaseUrl;

    private record CachedToken(String token, long expireAt) {
    }

    public WecomConfig config(Long orgId) {
        WecomConfig config = configMapper.selectOne(new LambdaQueryWrapper<WecomConfig>()
                .eq(WecomConfig::getOrgId, orgId).last("limit 1"));
        if (config == null && !defaultCorpId.isBlank()) {
            config = new WecomConfig();
            config.setOrgId(orgId);
            config.setCorpId(defaultCorpId);
            config.setSecret(defaultSecret);
            config.setOpenKfId(defaultOpenKfId);
            config.setToken(defaultToken);
            config.setEncodingAesKey(defaultAesKey);
            config.setMode(MODE_WECOM);
            config.setAccessMode(ACCESS_SELF);
            config.setHandoffStrategy(STRATEGY_LEAST_ACTIVE);
            config.setHandoffPrompt(1);
            config.setCardOnHandoff(0);
            config.setCardQrFallback(1);
            config.setEnabled(1);
        }
        if (config != null) {
            boolean dirty = false;
            if (!notBlank(config.getCorpId()) && notBlank(defaultCorpId)) {
                config.setCorpId(defaultCorpId);
                dirty = true;
            }
            if (notBlank(config.getCorpId()) && !notBlank(config.getSecret()) && notBlank(defaultSecret)) {
                config.setSecret(defaultSecret);
                dirty = true;
            }
            if (notBlank(config.getCorpId()) && !notBlank(config.getOpenKfId()) && notBlank(defaultOpenKfId)) {
                config.setOpenKfId(defaultOpenKfId);
                dirty = true;
            }
            if (dirty) {
                if (config.getId() == null) {
                    configMapper.insert(config);
                } else {
                    configMapper.updateById(config);
                }
            }
        }
        return config;
    }

    /** 微信客服版本：库表为空时按联合版兜底，兼容升级前的老配置；服务商代管强制独立版，绝不落进联合版分支 */
    public String mode(WecomConfig config) {
        boolean standalone = config != null && MODE_STANDALONE.equalsIgnoreCase(safe(config.getMode()));
        if (providerManaged(config) && !standalone) {
            log.error("invalid wecom config combination: accessMode=PROVIDER mode={} org={}, force STANDALONE",
                    config == null ? null : config.getMode(), config == null ? null : config.getOrgId());
            return MODE_STANDALONE;
        }
        return standalone ? MODE_STANDALONE : MODE_WECOM;
    }

    private boolean standalone(WecomConfig config) {
        return MODE_STANDALONE.equals(mode(config));
    }

    /** 接入方式：默认自营，PROVIDER 表示通过微信客服独立版服务商代管 */
    public String accessMode(WecomConfig config) {
        return config != null && ACCESS_PROVIDER.equalsIgnoreCase(safe(config.getAccessMode()))
                ? ACCESS_PROVIDER : ACCESS_SELF;
    }

    private boolean providerManaged(WecomConfig config) {
        return ACCESS_PROVIDER.equals(accessMode(config));
    }

    /** 当前版本实际使用的 Secret：联合版用应用 Secret，独立版用独立版 Secret，两边互不覆盖 */
    private String effectiveSecret(WecomConfig config) {
        if (config == null) {
            return "";
        }
        return standalone(config) ? safe(config.getStandaloneSecret()) : safe(config.getSecret());
    }

    public Map<String, Object> configView(Long orgId, String callbackUrl) {
        WecomConfig config = config(orgId);
        Map<String, Object> view = new LinkedHashMap<>();
        boolean providerManaged = providerManaged(config);
        com.qiming.ai.entity.WecomProviderAuth providerAuth = providerManaged && orgId != null
                ? providerTokenService.activeAuthByOrg(orgId) : null;
        boolean configured = providerManaged
                ? providerAuth != null
                : (config != null && notBlank(config.getCorpId()) && notBlank(effectiveSecret(config)));
        view.put("configured", configured);
        view.put("mode", mode(config));
        view.put("accessMode", accessMode(config));
        view.put("providerAuthorized", providerAuth != null);
        view.put("providerCorpId", providerAuth == null ? "" : safe(providerAuth.getAuthorizedCorpId()));
        view.put("providerCorpName", providerAuth == null ? "" : safe(providerAuth.getCorpName()));
        view.put("platformHandoff", MODE_STANDALONE.equals(mode(config)));
        view.put("handoffStrategy", config == null || !notBlank(config.getHandoffStrategy())
                ? STRATEGY_LEAST_ACTIVE : config.getHandoffStrategy());
        view.put("handoffPrompt", config == null || config.getHandoffPrompt() == null ? 1 : config.getHandoffPrompt());
        view.put("cardOnHandoff", config == null || config.getCardOnHandoff() == null ? 0 : config.getCardOnHandoff());
        view.put("cardGuideText", config == null ? "" : safe(config.getCardGuideText()));
        view.put("cardQrFallback", config == null || config.getCardQrFallback() == null ? 1 : config.getCardQrFallback());
        // 服务商代管下统一展示授权企业的 corpId，不混用 wecom_config 里残留的自营 CorpID
        String effectiveCorpId = providerManaged
                ? (providerAuth == null ? "" : safe(providerAuth.getAuthorizedCorpId()))
                : (config == null ? "" : safe(config.getCorpId()));
        view.put("corpId", effectiveCorpId);
        view.put("secret", config == null || config.getSecret() == null ? "" : mask(config.getSecret()));
        view.put("standaloneSecret", config == null || config.getStandaloneSecret() == null
                ? "" : mask(config.getStandaloneSecret()));
        view.put("appSecret", config == null || config.getAppSecret() == null ? "" : mask(config.getAppSecret()));
        view.put("openKfId", config == null ? "" : safe(config.getOpenKfId()));
        view.put("token", config == null ? "" : safe(config.getToken()));
        view.put("encodingAesKey", config == null || config.getEncodingAesKey() == null
                ? "" : mask(config.getEncodingAesKey()));
        view.put("agentId", config == null ? "" : safe(config.getAgentId()));
        String customCallback = config == null || config.getCallbackUrl() == null ? "" : config.getCallbackUrl().trim();
        String effectiveCallback = notBlank(customCallback) ? customCallback : callbackUrl;
        // 兼容历史保存的「缺 /qiming 前缀」回调地址，统一按公网前缀展示
        if (notBlank(customCallback) && notBlank(callbackUrl)
                && callbackUrl.endsWith("/qiming/api/wecom/callback")
                && customCallback.equalsIgnoreCase(
                callbackUrl.replace("/qiming/api/wecom/callback", "/api/wecom/callback"))) {
            effectiveCallback = callbackUrl;
        }
        view.put("callbackUrl", effectiveCallback);
        view.put("defaultCallbackUrl", callbackUrl);
        view.put("customCallbackUrl", customCallback);
        view.put("callbackReady", config != null && notBlank(config.getToken())
                && notBlank(config.getEncodingAesKey()));
        view.put("lastSyncAt", config == null ? null : config.getLastSyncAt());
        view.put("chatReady", config != null && notBlank(config.getOpenKfId()));
        view.put("autoReply", config == null ? 1 : (config.getAutoReply() == null ? 1 : config.getAutoReply()));
        view.put("autoReplyPrompt", config == null ? "" : safe(config.getAutoReplyPrompt()));
        view.put("autoReplyMax", config == null || config.getAutoReplyMax() == null ? 15 : config.getAutoReplyMax());
        view.put("autoReplyFreshMinutes", config == null || config.getAutoReplyFreshMinutes() == null
                || config.getAutoReplyFreshMinutes() <= 0 ? 10 : config.getAutoReplyFreshMinutes());
        view.put("humanDelay", config == null || config.getHumanDelay() == null ? 1 : config.getHumanDelay());
        view.put("aiSuggest", config == null || config.getAiSuggest() == null ? 1 : config.getAiSuggest());
        view.put("welcomeMessage", sanitizeWelcomeMessage(config == null ? null : config.getWelcomeMessage()));
        view.put("kfList", kfViews(orgId));
        return view;
    }

    /**
     * 客服消息通道是否就绪：提醒降级链判断用，不抛异常，未配置时交给下一个通道
     */
    public boolean chatReady(Long orgId) {
        WecomConfig config = config(orgId);
        if (providerManaged(config)) {
            return providerTokenService.hasActiveAuth(orgId) && notBlank(config.getOpenKfId());
        }
        return config != null && notBlank(config.getCorpId()) && notBlank(effectiveSecret(config))
                && notBlank(config.getOpenKfId());
    }

    public List<Map<String, Object>> kfViews(Long orgId) {
        // 只返回当前有效的客服账号：停用的历史账号、已取消授权的旧账号不参与页面计数与筛选
        List<WecomKf> list = kfMapper.selectList(new LambdaQueryWrapper<WecomKf>()
                .eq(WecomKf::getOrgId, orgId)
                .and(w -> w.isNull(WecomKf::getDisabled).or().eq(WecomKf::getDisabled, 0))
                .orderByAsc(WecomKf::getId));
        return list.stream().map(kf -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("openKfId", kf.getOpenKfId());
            view.put("name", notBlank(kf.getName()) ? kf.getName() : kf.getOpenKfId());
            view.put("lastSyncAt", kf.getLastSyncAt());
            view.put("aiEnabled", kf.getAiEnabled() == null ? 1 : kf.getAiEnabled());
            view.put("aiPrompt", safe(kf.getAiPrompt()));
            view.put("aiMax", kf.getAiMax());
            // 区分 null（历史/新建未配置，使用默认知识源）与空串（用户明确取消全部知识源）
            view.put("aiScope", kf.getAiScope() == null ? defaultScope() : kf.getAiScope());
            view.put("aiConfig", aiPolicy(kf));
            view.put("handoffAgentId", kf.getHandoffAgentId());
            view.put("disabled", kf.getDisabled() == null ? 0 : kf.getDisabled());
            return view;
        }).toList();
    }

    /**
     * 保存单个客服账号的 AI 自动回复配置（不调用企微接口，仅本地配置）
     */
    @Transactional
    public Map<String, Object> saveKfAi(Long orgId, Map<String, Object> body) {
        String openKfId = Objects.toString(body.get("openKfId"), "").trim();
        if (!notBlank(openKfId)) {
            throw new BizException("请选择客服账号");
        }
        WecomKf kf = kfMapper.selectOne(new LambdaQueryWrapper<WecomKf>()
                .eq(WecomKf::getOrgId, orgId).eq(WecomKf::getOpenKfId, openKfId).last("limit 1"));
        boolean isNew = kf == null;
        if (isNew) {
            kf = new WecomKf();
            kf.setOrgId(orgId);
            kf.setOpenKfId(openKfId);
            String name = Objects.toString(body.get("name"), "").trim();
            kf.setName(name.isEmpty() ? openKfId : name);
            kf.setAiEnabled(1);
            kf.setAiScope(defaultScope());
        }
        if (body.get("aiEnabled") != null) {
            kf.setAiEnabled(Boolean.parseBoolean(String.valueOf(body.get("aiEnabled"))) ? 1 : 0);
        }
        if (body.get("aiPrompt") != null) {
            kf.setAiPrompt(Objects.toString(body.get("aiPrompt")));
        }
        if (body.containsKey("aiMax")) {
            String max = Objects.toString(body.get("aiMax"), "").trim();
            kf.setAiMax(max.isEmpty() ? null : Integer.valueOf(max));
        }
        if (body.get("aiScope") != null) {
            kf.setAiScope(Objects.toString(body.get("aiScope")));
        }
        boolean clearHandoffAgent = false;
        if (body.containsKey("handoffAgentId")) {
            // 独立版按 open_kfid 路由默认接待坐席：传空或 null 表示清空，回到自动分配
            Object rawAgent = body.get("handoffAgentId");
            String text = rawAgent == null ? "" : Objects.toString(rawAgent, "").trim();
            if (text.isEmpty() || "null".equalsIgnoreCase(text)) {
                kf.setHandoffAgentId(null);
                clearHandoffAgent = true;
            } else {
                try {
                    Long agentId = Long.valueOf(text);
                    SysUser agent = userMapper.selectById(agentId);
                    if (!agentEligible(agent, orgId)) {
                        throw new BizException("默认接待坐席必须是本机构在职的招生顾问、校长或老师");
                    }
                    kf.setHandoffAgentId(agentId);
                } catch (NumberFormatException e) {
                    throw new BizException("默认接待坐席参数不正确");
                }
            }
        }
        if (body.get("aiConfig") != null) {
            try {
                Object rawConfig = body.get("aiConfig");
                Map<String, Object> config = rawConfig instanceof Map<?, ?> map
                        ? new LinkedHashMap<>((Map<String, Object>) map) : new LinkedHashMap<>();
                // 新老字段统一夹紧：越界数值回落默认，非法类型回落到 TRIAL，不报 500
                kf.setAiConfigJson(objectMapper.writeValueAsString(normalizeAiConfig(config)));
            } catch (BizException e) {
                // 归属顾问格式等业务校验要原样返回，不能被下面的通用提示吞掉
                throw e;
            } catch (Exception e) {
                throw new BizException("AI 接待策略保存失败");
            }
        }
        if (isNew) {
            kfMapper.insert(kf);
        } else {
            kfMapper.updateById(kf);
            if (clearHandoffAgent) {
                // updateById 默认忽略 null 字段，清空默认接待坐席需要用显式 update
                kfMapper.update(null, new LambdaUpdateWrapper<WecomKf>()
                        .eq(WecomKf::getId, kf.getId())
                        .set(WecomKf::getHandoffAgentId, null));
            }
        }
        return kfViews(orgId).stream()
                .filter(item -> openKfId.equals(item.get("openKfId")))
                .findFirst()
                .orElse(Map.of("openKfId", openKfId));
    }

    // ---------------- 客服账号管理 ----------------

    public List<Map<String, Object>> remoteKfAccounts(Long orgId) {
        WecomConfig config = requireConfig(orgId);
        String token = accessToken(config);
        JsonNode data = callPost(token, "/kf/account/list", objectMapper.createObjectNode()
                .put("offset", 0).put("limit", 100));
        List<Map<String, Object>> list = new ArrayList<>();
        for (JsonNode node : data.path("account_list")) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("openKfId", node.path("open_kfid").asText());
            view.put("name", node.path("name").asText());
            view.put("avatar", node.path("avatar").asText(""));
            list.add(view);
        }
        return list;
    }

    public String addKfAccount(Long orgId, String name) {
        if (!notBlank(name)) {
            throw new BizException("请填写客服名称");
        }
        WecomConfig config = requireConfig(orgId);
        String token = accessToken(config);
        JsonNode data = callPost(token, "/kf/account/add", objectMapper.createObjectNode().put("name", name.trim()));
        String openKfId = data.path("open_kfid").asText("");
        refreshKfAccounts(config, token, orgId);
        return openKfId;
    }

    public void updateKfAccount(Long orgId, String openKfId, String name) {
        if (!notBlank(openKfId) || !notBlank(name)) {
            throw new BizException("请填写客服ID与名称");
        }
        WecomConfig config = requireConfig(orgId);
        String token = accessToken(config);
        ObjectNode body = objectMapper.createObjectNode();
        body.put("open_kfid", openKfId);
        body.put("name", name.trim());
        callPost(token, "/kf/account/update", body);
        WecomKf kf = kfMapper.selectOne(new LambdaQueryWrapper<WecomKf>()
                .eq(WecomKf::getOrgId, orgId).eq(WecomKf::getOpenKfId, openKfId).last("limit 1"));
        if (kf != null) {
            kf.setName(name.trim());
            kfMapper.updateById(kf);
        }
    }

    public void deleteKfAccount(Long orgId, String openKfId) {
        if (!notBlank(openKfId)) {
            throw new BizException("请选择客服账号");
        }
        WecomConfig config = requireConfig(orgId);
        String token = accessToken(config);
        ObjectNode body = objectMapper.createObjectNode();
        body.put("open_kfid", openKfId);
        callPost(token, "/kf/account/del", body);
        WecomKf kf = kfMapper.selectOne(new LambdaQueryWrapper<WecomKf>()
                .eq(WecomKf::getOrgId, orgId).eq(WecomKf::getOpenKfId, openKfId).last("limit 1"));
        if (kf != null) {
            kfMapper.deleteById(kf.getId());
        }
    }

    public String contactWay(Long orgId, String openKfId, String scene) {
        WecomConfig config = requireConfig(orgId);
        String token = accessToken(config);
        ObjectNode body = objectMapper.createObjectNode();
        body.put("open_kfid", notBlank(openKfId) ? openKfId : config.getOpenKfId());
        body.put("scene", notBlank(scene) ? scene : "qiming");
        JsonNode data = callPost(token, "/kf/add_contact_way", body);
        return data.path("url").asText("");
    }

    // ---------------- 接待人员管理 ----------------

    /**
     * 接待人员列表（页面用）：企微未配置、凭据失效、接口无权限或网络异常时降级为空列表 + 可读提示，
     * 不再把企微错误码包装成 500，避免前端整页报错
     */
    public Map<String, Object> servicersResult(Long orgId, String openKfId) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (standalone(config(orgId))) {
            result.put("items", List.of());
            result.put("message", "当前为微信客服独立版，没有企微「接待人员」接口；转人工请使用平台内坐席认领 / 分配");
            return result;
        }
        try {
            result.put("items", servicers(orgId, openKfId));
            result.put("message", "");
        } catch (Exception e) {
            result.put("items", List.of());
            result.put("message", degradeMessage(e));
            log.warn("wecom servicers degraded org={} kf={}: {}", orgId, openKfId, e.getMessage());
        }
        return result;
    }

    /**
     * 企业成员列表（页面用）：同上，权限/配置问题降级为空列表 + 可读提示
     */
    public Map<String, Object> membersResult(Long orgId) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (standalone(config(orgId))) {
            result.put("items", List.of());
            result.put("message", "当前为微信客服独立版，无需读取企业微信通讯录；接待坐席直接在本平台员工中选择");
            return result;
        }
        try {
            result.put("items", members(orgId));
            result.put("message", "");
        } catch (Exception e) {
            result.put("items", List.of());
            result.put("message", degradeMessage(e));
            log.warn("wecom members degraded org={}: {}", orgId, e.getMessage());
        }
        return result;
    }

    private String degradeMessage(Exception e) {
        String reason = e.getMessage() == null ? "" : e.getMessage().trim();
        if (e instanceof BizException && notBlank(reason)) {
            return reason;
        }
        return notBlank(reason) ? "企微未配置或凭据无效：" + reason : "企微未配置或凭据无效";
    }

    public List<Map<String, Object>> servicers(Long orgId, String openKfId) {
        return servicers(orgId, openKfId, false);
    }

    private List<Map<String, Object>> servicers(Long orgId, String openKfId, boolean forceRefresh) {
        WecomConfig config = requireConfig(orgId);
        String token = accessToken(config);
        String kfId = notBlank(openKfId) ? openKfId.trim() : config.getOpenKfId();
        if (!notBlank(kfId)) {
            throw new BizException("缺少客服账号 ID（open_kfid）");
        }
        String cacheKey = servicerCacheKey(orgId, kfId);
        if (!forceRefresh) {
            CachedServicers cached = servicerCache.get(cacheKey);
            if (cached != null && cached.expireAt() > System.currentTimeMillis()) {
                return cached.items();
            }
        }
        // 企微「获取接待人员列表」是 GET + query 参数（open_kfid），不是 POST JSON
        String url = API + "/kf/servicer/list?access_token=" + encode(token)
                + "&open_kfid=" + encode(kfId);
        JsonNode data;
        try {
            data = request(url, null);
        } catch (BizException e) {
            if (isForbidden(e)) {
                throw new BizException(502, "当前企业微信未开放「接待人员」接口（48002）。"
                        + "请在企微后台「微信客服 → 客服账号 → 接待人员」手动添加，"
                        + "成员 userid 可从本页下方成员列表复制");
            }
            throw e;
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (JsonNode node : data.path("servicer_list")) {
            String userId = node.path("userid").asText("");
            Map<String, Object> view = new LinkedHashMap<>();
            if (!notBlank(userId)) {
                // 按部门接待时返回 department_id，没有具体 userid
                long deptId = node.path("department_id").asLong(0);
                if (deptId <= 0) {
                    continue;
                }
                view.put("userId", "dept:" + deptId);
                view.put("status", node.path("status").asInt(1));
                view.put("name", "部门 #" + deptId);
                list.add(view);
                continue;
            }
            view.put("userId", userId);
            // 注意：servicer/list 的 status：0 接待中，1 停止接待
            view.put("status", node.path("status").asInt(0));
            view.put("name", memberName(token, userId));
            list.add(view);
        }
        servicerCache.put(cacheKey, new CachedServicers(List.copyOf(list), System.currentTimeMillis() + SERVICER_CACHE_TTL_MILLIS));
        return list;
    }

    private String servicerCacheKey(Long orgId, String openKfId) {
        return orgId + ":" + safe(openKfId);
    }

    private void invalidateServicerCache(Long orgId, String openKfId) {
        if (notBlank(openKfId)) {
            servicerCache.remove(servicerCacheKey(orgId, openKfId.trim()));
        } else {
            invalidateServicerCacheOrg(orgId);
        }
    }

    private void invalidateServicerCacheOrg(Long orgId) {
        if (orgId == null) {
            return;
        }
        String prefix = orgId + ":";
        servicerCache.keySet().removeIf(key -> key.startsWith(prefix));
    }

    public void addServicer(Long orgId, String openKfId, List<String> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            throw new BizException("请选择接待人员");
        }
        WecomConfig config = requireConfig(orgId);
        String token = accessToken(config);
        ObjectNode body = objectMapper.createObjectNode();
        body.put("open_kfid", openKfId);
        ArrayNode arr = body.putArray("userid_list");
        userIds.forEach(arr::add);
        try {
            callPost(token, "/kf/servicer/add", body);
            invalidateServicerCache(orgId, openKfId);
        } catch (BizException e) {
            if (isForbidden(e)) {
                throw new BizException(502, "当前企业微信未开放接待人员接口，请在企微后台手动添加成员 "
                        + userIds + " 为该客服的接待人员");
            }
            throw e;
        }
    }

    public void deleteServicer(Long orgId, String openKfId, List<String> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            throw new BizException("请选择要移除的接待人员");
        }
        WecomConfig config = requireConfig(orgId);
        String token = accessToken(config);
        ObjectNode body = objectMapper.createObjectNode();
        body.put("open_kfid", openKfId);
        ArrayNode arr = body.putArray("userid_list");
        userIds.forEach(arr::add);
        try {
            callPost(token, "/kf/servicer/del", body);
            invalidateServicerCache(orgId, openKfId);
        } catch (BizException e) {
            if (isForbidden(e)) {
                throw new BizException(502, "当前企业微信未开放接待人员接口，请在企微后台手动移除");
            }
            throw e;
        }
    }

    public List<Map<String, Object>> members(Long orgId) {
        WecomConfig config = requireConfig(orgId);
        String token = appToken(config);
        String url = API + "/user/list?access_token=" + encode(token) + "&department_id=1&fetch_child=1";
        JsonNode data = request(url, null);
        List<Map<String, Object>> list = new ArrayList<>();
        for (JsonNode node : data.path("userlist")) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("userId", node.path("userid").asText());
            view.put("name", node.path("name").asText());
            view.put("mobile", node.path("mobile").asText(""));
            list.add(view);
        }
        return list;
    }

    // ---------------- 通讯录成员与平台员工账号同步 ----------------

    /** 企微通讯录成员（仅已激活成员），用于匹配平台员工 wecom_userid */
    private record AddressMember(String userId, String name, String mobile, String position,
                                 List<Long> departmentIds, Long mainDepartmentId) {
    }

    private record CampusResolution(Long campusId, String campusName, String status, String reason) {
        static CampusResolution none(String reason) {
            return new CampusResolution(null, "", "NONE", reason);
        }

        static CampusResolution conflict(String reason) {
            return new CampusResolution(null, "", "CONFLICT", reason);
        }
    }

    private record AddressBookSnapshot(List<AddressMember> active, Map<String, Integer> statusByUserId,
                                       Map<String, String> nameByUserId) {
    }

    private record MemberStatusInfo(Integer status, String name) {
    }

    private AddressBookSnapshot addressBookSnapshot(WecomConfig config) {
        String token = appToken(config);
        // 第三方应用/服务商应用的可见范围可能不包含根部门 1，直接查 department_id=1 会返回 60011；
        // 先读取应用可见部门，再按可见部门读取成员。
        List<Long> visibleDepts = new ArrayList<>();
        try {
            JsonNode deptData = request(API + "/department/list?access_token=" + encode(token), null);
            for (JsonNode dept : deptData.path("department")) {
                long id = dept.path("id").asLong(0);
                if (id > 0 && !visibleDepts.contains(id)) {
                    visibleDepts.add(id);
                }
            }
        } catch (BizException e) {
            String reason = e.getMessage() == null ? "" : e.getMessage().trim();
            throw new BizException(502, "读取企业微信部门列表失败：" + reason
                    + "。请确认企业微信应用可见范围已配置，服务商代管需企业已授权通讯录权限");
        }
        if (visibleDepts.isEmpty()) {
            throw new BizException(502, "当前企业微信应用可见范围为空，无法读取通讯录成员："
                    + "请在企业微信管理后台 → 应用管理 → 该应用 → 可见范围 添加部门或成员");
        }
        List<JsonNode> userNodes = new ArrayList<>();
        BizException lastError = null;
        if (visibleDepts.contains(1L)) {
            try {
                JsonNode data = request(API + "/user/list?access_token=" + encode(token)
                        + "&department_id=1&fetch_child=1", null);
                data.path("userlist").forEach(userNodes::add);
            } catch (BizException e) {
                lastError = e;
            }
        } else {
            for (Long deptId : visibleDepts) {
                try {
                    JsonNode data = request(API + "/user/list?access_token=" + encode(token)
                            + "&department_id=" + deptId + "&fetch_child=0", null);
                    data.path("userlist").forEach(userNodes::add);
                } catch (BizException e) {
                    lastError = e;
                }
            }
        }
        if (userNodes.isEmpty() && lastError != null) {
            String reason = lastError.getMessage() == null ? "" : lastError.getMessage().trim();
            throw new BizException(502, "读取企业微信通讯录失败：" + reason
                    + "。请确认应用可见范围包含目标部门或成员；服务商代管需服务商应用已开通通讯录权限");
        }
        List<AddressMember> list = new ArrayList<>();
        Map<String, Integer> statusByUserId = new LinkedHashMap<>();
        Map<String, String> nameByUserId = new LinkedHashMap<>();
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode node : userNodes) {
            String userId = node.path("userid").asText("").trim();
            if (userId.isEmpty() || !seen.add(userId)) {
                continue;
            }
            String name = node.path("name").asText("").trim();
            // status：1 已激活；2 已禁用 / 4 未激活 / 5 退出企业
            int status = node.path("status").asInt(1);
            statusByUserId.put(userId, status);
            if (notBlank(name)) {
                nameByUserId.put(userId, name);
            }
            if (status != 1) {
                continue;
            }
            List<Long> departmentIds = new ArrayList<>();
            for (JsonNode dept : node.path("department")) {
                long id = dept.asLong(0);
                if (id > 0 && !departmentIds.contains(id)) {
                    departmentIds.add(id);
                }
            }
            long mainDepartmentId = node.path("main_department").asLong(0);
            if (mainDepartmentId <= 0 && !departmentIds.isEmpty()) {
                mainDepartmentId = departmentIds.get(0);
            }
            list.add(new AddressMember(userId, name,
                    node.path("mobile").asText("").trim(), node.path("position").asText("").trim(),
                    departmentIds, mainDepartmentId));
        }
        return new AddressBookSnapshot(list, statusByUserId, nameByUserId);
    }

    private List<AddressMember> addressBookMembers(WecomConfig config) {
        return addressBookSnapshot(config).active();
    }

    private String memberStatusLabel(int status) {
        return switch (status) {
            case 2 -> "已禁用";
            case 4 -> "未激活";
            case 5 -> "已退出企业";
            default -> "状态异常(" + status + ")";
        };
    }

    /** 对通讯录列表未返回的已绑定成员，尝试通过 user/get 查询禁用/退出状态 */
    private MemberStatusInfo fetchMemberStatus(WecomConfig config, String userId) {
        if (!notBlank(userId)) {
            return null;
        }
        try {
            String token = appToken(config);
            String url = API + "/user/get?access_token=" + encode(token) + "&userid=" + encode(userId);
            JsonNode data = request(url, null);
            int status = data.path("status").asInt(1);
            return new MemberStatusInfo(status, data.path("name").asText("").trim());
        } catch (Exception e) {
            return null;
        }
    }

    /** 判断已绑定成员是否已禁用/未激活/退出企业；返回 null 表示正常或无法确认 */
    private MemberStatusInfo isInactiveMember(WecomConfig config, String userId, AddressBookSnapshot snapshot) {
        if (!notBlank(userId) || snapshot == null) {
            return null;
        }
        Integer status = snapshot.statusByUserId().get(userId);
        String name = snapshot.nameByUserId().getOrDefault(userId, "");
        if (status == null) {
            MemberStatusInfo info = fetchMemberStatus(config, userId);
            if (info != null) {
                status = info.status();
                if (notBlank(info.name())) {
                    name = info.name();
                }
            }
        }
        if (status == null || status == 1) {
            return null;
        }
        return new MemberStatusInfo(status, name);
    }

    /** 同名/同手机号多人命中时，用员工当前校区匹配候选成员的部门映射校区来消歧 */
    private List<AddressMember> narrowByCampus(List<AddressMember> hits, Long staffCampusId,
                                               Map<Long, WecomDepartment> deptMap, Map<Long, Campus> campusMap) {
        if (staffCampusId == null || hits == null || hits.size() <= 1) {
            return List.of();
        }
        List<AddressMember> matched = new ArrayList<>();
        for (AddressMember member : hits) {
            CampusResolution resolution = resolveMemberCampus(member, deptMap, campusMap);
            if ("OK".equals(resolution.status()) && Objects.equals(staffCampusId, resolution.campusId())) {
                matched.add(member);
            }
        }
        return matched;
    }

    /**
     * 按企微部门→校区映射推导成员所属校区：
     * 1) 主部门已映射校区时优先用主部门；
     * 2) 否则合并所有所属部门的映射，唯一校区才生效；
     * 3) 多个部门映射到不同校区时返回冲突，需人工确认，不自动改员工校区。
     */
    private CampusResolution resolveMemberCampus(AddressMember member, Map<Long, WecomDepartment> deptMap,
                                                 Map<Long, Campus> campusMap) {
        if (member == null) {
            return CampusResolution.none("未匹配企业微信成员");
        }
        List<Long> deptIds = member.departmentIds() == null ? List.of() : member.departmentIds();
        Long mainDeptId = member.mainDepartmentId();
        if (mainDeptId == null || mainDeptId <= 0) {
            mainDeptId = deptIds.isEmpty() ? null : deptIds.get(0);
        }
        if (mainDeptId != null) {
            WecomDepartment mainDept = deptMap.get(mainDeptId);
            if (mainDept != null && mainDept.getCampusId() != null) {
                Campus campus = campusMap.get(mainDept.getCampusId());
                if (campus != null) {
                    return new CampusResolution(campus.getId(), safe(campus.getName()), "OK",
                            "按主部门「" + safe(mainDept.getName()) + "」映射到「" + safe(campus.getName()) + "」");
                }
            }
        }
        Map<Long, String> mappedCampuses = new LinkedHashMap<>();
        for (Long deptId : deptIds) {
            WecomDepartment department = deptMap.get(deptId);
            if (department == null || department.getCampusId() == null) {
                continue;
            }
            Campus campus = campusMap.get(department.getCampusId());
            if (campus != null) {
                mappedCampuses.putIfAbsent(campus.getId(), safe(campus.getName()));
            }
        }
        if (mappedCampuses.isEmpty()) {
            return CampusResolution.none("所属企微部门尚未映射校区");
        }
        if (mappedCampuses.size() == 1) {
            Map.Entry<Long, String> entry = mappedCampuses.entrySet().iterator().next();
            return new CampusResolution(entry.getKey(), entry.getValue(), "OK",
                    "按所属部门映射到「" + entry.getValue() + "」");
        }
        return CampusResolution.conflict("所属多个企微部门映射到不同校区（"
                + String.join("、", mappedCampuses.values()) + "），需人工确认校区");
    }

    private Map<Long, WecomDepartment> departmentMap(Long orgId) {
        Map<Long, WecomDepartment> map = new LinkedHashMap<>();
        for (WecomDepartment department : departmentMapper.selectList(new LambdaQueryWrapper<WecomDepartment>()
                .eq(WecomDepartment::getOrgId, orgId))) {
            map.put(department.getDeptId(), department);
        }
        return map;
    }

    private Map<Long, Campus> campusMap(Long orgId) {
        Map<Long, Campus> map = new LinkedHashMap<>();
        for (Campus campus : campusMapper.selectList(new LambdaQueryWrapper<Campus>()
                .eq(Campus::getOrgId, orgId))) {
            map.put(campus.getId(), campus);
        }
        return map;
    }

    private static String normalizeMobileKey(String raw) {
        if (raw == null) {
            return "";
        }
        String digits = raw.replaceAll("[^0-9]", "");
        if (digits.length() == 15 && digits.startsWith("0086")) {
            digits = digits.substring(4);
        } else if (digits.length() == 13 && digits.startsWith("86")) {
            digits = digits.substring(2);
        }
        return digits;
    }

    // ==================== 企微部门树与校区映射 ====================

    /** 读取本地已同步的企微部门树（按父子层级与排序展开） */
    public Map<String, Object> departmentList(Long orgId) {
        return departmentView(orgId);
    }

    /** 每天凌晨自动同步已启用过部门同步的机构部门树（保留已有校区映射） */
    @Scheduled(cron = "0 30 3 * * ?")
    public void scheduledDepartmentSync() {
        List<WecomDepartment> rows = departmentMapper.selectList(new LambdaQueryWrapper<WecomDepartment>()
                .select(WecomDepartment::getOrgId));
        Set<Long> orgIds = rows.stream().map(WecomDepartment::getOrgId)
                .filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        WecomAccessCenterService center = accessCenterProvider.getIfAvailable();
        for (Long orgId : orgIds) {
            if (center != null && !center.isCapabilityEnabled(orgId, "ADDRESS_BOOK")) {
                continue;
            }
            try {
                Map<String, Object> result = syncDepartments(orgId);
                log.info("scheduled wecom department sync org={} message={}", orgId, result.get("message"));
                if (center != null) {
                    int changed = (result.get("created") instanceof Number c ? c.intValue() : 0)
                            + (result.get("updated") instanceof Number u ? u.intValue() : 0);
                    center.recordScheduledSync(orgId, "DEPARTMENT", changed, 0, "");
                }
            } catch (Exception e) {
                log.debug("scheduled wecom department sync skipped org={}: {}", orgId, e.getMessage());
                if (center != null) {
                    center.recordScheduledSync(orgId, "DEPARTMENT", 0, 1, e.getMessage());
                }
            }
        }
    }

    /** 每天凌晨在部门同步后，对已启用过组织同步的机构自动执行安全的成员匹配与校区同步 */
    @Scheduled(cron = "0 40 3 * * ?")
    public void scheduledMemberSync() {
        List<WecomDepartment> rows = departmentMapper.selectList(new LambdaQueryWrapper<WecomDepartment>()
                .select(WecomDepartment::getOrgId));
        Set<Long> orgIds = rows.stream().map(WecomDepartment::getOrgId)
                .filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        WecomAccessCenterService center = accessCenterProvider.getIfAvailable();
        for (Long orgId : orgIds) {
            if (center != null && !center.isCapabilityEnabled(orgId, "ADDRESS_BOOK")) {
                continue;
            }
            try {
                Map<String, Object> result = syncMembers(orgId, List.of());
                log.info("scheduled wecom member sync org={} message={}", orgId, result.get("message"));
                if (center != null) {
                    int updated = result.get("updated") instanceof Number n ? n.intValue() : 0;
                    center.recordScheduledSync(orgId, "STAFF_BIND", updated, 0, "");
                }
            } catch (Exception e) {
                log.debug("scheduled wecom member sync skipped org={}: {}", orgId, e.getMessage());
                if (center != null) {
                    center.recordScheduledSync(orgId, "STAFF_BIND", 0, 1, e.getMessage());
                }
            }
        }
    }

    /**
     * 拉取企微部门树（同步到 wecom_department）与已激活成员（带所属部门/主部门），供平台组织自动同步使用
     */
    public Map<String, Object> orgAddressBook(Long orgId) {
        WecomConfig config = requireConfig(orgId);
        if (standalone(config) && !providerManaged(config) && !notBlank(config.getAppSecret())) {
            throw new BizException(502, "当前为微信客服独立版，无法直接用独立版 Secret 读取企业微信通讯录；"
                    + "请在「渠道设置 → 对接配置」填写具备通讯录权限的「企业应用 Secret（用于读通讯录）」，或使用服务商代管同步");
        }
        syncDepartments(orgId);
        AddressBookSnapshot snapshot = addressBookSnapshot(config);
        List<Map<String, Object>> departments = new ArrayList<>();
        for (WecomDepartment dept : departmentMapper.selectList(new LambdaQueryWrapper<WecomDepartment>()
                .eq(WecomDepartment::getOrgId, orgId)
                .orderByAsc(WecomDepartment::getOrderNo).orderByAsc(WecomDepartment::getDeptId))) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("deptId", dept.getDeptId());
            row.put("name", safe(dept.getName()));
            row.put("parentId", dept.getParentId() == null ? 0L : dept.getParentId());
            row.put("orderNo", dept.getOrderNo() == null ? 0 : dept.getOrderNo());
            row.put("campusId", dept.getCampusId());
            departments.add(row);
        }
        List<Map<String, Object>> members = new ArrayList<>();
        for (AddressMember member : snapshot.active()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("userId", member.userId());
            row.put("name", safe(member.name()));
            row.put("mobile", safe(member.mobile()));
            row.put("position", safe(member.position()));
            row.put("departmentIds", member.departmentIds() == null ? List.of() : member.departmentIds());
            row.put("mainDepartmentId", member.mainDepartmentId());
            members.add(row);
        }
        Map<String, Integer> inactiveStatus = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : snapshot.statusByUserId().entrySet()) {
            if (entry.getValue() != null && entry.getValue() != 1) {
                inactiveStatus.put(entry.getKey(), entry.getValue());
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("departments", departments);
        result.put("members", members);
        result.put("inactiveStatus", inactiveStatus);
        result.put("inactiveNames", snapshot.nameByUserId());
        return result;
    }

    /** 从企业微信同步部门树：只更新部门名称/父级/排序，保留已配置的校区映射 */
    public Map<String, Object> syncDepartments(Long orgId) {
        WecomConfig config = requireConfig(orgId);
        if (standalone(config) && !providerManaged(config) && !notBlank(config.getAppSecret())) {
            throw new BizException(502, "当前为微信客服独立版，无法直接用独立版 Secret 读取企业微信部门；"
                    + "请在「渠道设置 → 对接配置」填写具备通讯录权限的「企业应用 Secret（用于读通讯录）」，或使用服务商代管同步");
        }
        String token = appToken(config);
        JsonNode data;
        try {
            data = request(API + "/department/list?access_token=" + encode(token), null);
        } catch (BizException e) {
            throw new BizException(502, "读取企业微信部门失败：" + safe(e.getMessage())
                    + "。请确认企微应用具备通讯录权限且可见范围包含对应部门；服务商代管需企业已授权通讯录权限");
        }
        if (data.path("department").isEmpty()) {
            throw new BizException(502, "企业微信未返回任何可见部门：请在企业微信管理后台 → 应用管理 → 该应用 → 可见范围 添加部门或成员");
        }
        LocalDateTime now = LocalDateTime.now();
        Set<Long> seen = new LinkedHashSet<>();
        int created = 0;
        int updated = 0;
        for (JsonNode node : data.path("department")) {
            long deptId = node.path("id").asLong(0);
            if (deptId <= 0) {
                continue;
            }
            seen.add(deptId);
            String name = node.path("name").asText("").trim();
            long parentId = node.path("parentid").asLong(0);
            int orderNo = node.path("order").asInt(0);
            WecomDepartment row = departmentMapper.selectOne(new LambdaQueryWrapper<WecomDepartment>()
                    .eq(WecomDepartment::getOrgId, orgId)
                    .eq(WecomDepartment::getDeptId, deptId)
                    .last("limit 1"));
            if (row == null) {
                row = new WecomDepartment();
                row.setOrgId(orgId);
                row.setDeptId(deptId);
                row.setName(name);
                row.setParentId(parentId);
                row.setOrderNo(orderNo);
                row.setSyncedAt(now);
                row.setCreatedAt(now);
                row.setUpdatedAt(now);
                departmentMapper.insert(row);
                created++;
            } else {
                row.setName(name);
                row.setParentId(parentId);
                row.setOrderNo(orderNo);
                row.setSyncedAt(now);
                row.setUpdatedAt(now);
                departmentMapper.updateById(row);
                updated++;
            }
        }
        int removed = 0;
        if (!seen.isEmpty()) {
            List<WecomDepartment> stale = departmentMapper.selectList(new LambdaQueryWrapper<WecomDepartment>()
                            .eq(WecomDepartment::getOrgId, orgId)).stream()
                    .filter(item -> !seen.contains(item.getDeptId())).toList();
            for (WecomDepartment item : stale) {
                departmentMapper.deleteById(item.getId());
                removed++;
            }
        }
        Map<String, Object> view = departmentView(orgId);
        view.put("created", created);
        view.put("updated", updated);
        view.put("removed", removed);
        view.put("message", "部门同步完成：共 " + seen.size() + " 个部门（新增 " + created + "，更新 " + updated
                + (removed > 0 ? "，移除 " + removed : "") + "）");
        return view;
    }

    /** 把企微部门映射到平台校区；campusId 为空表示取消映射 */
    public Map<String, Object> mapDepartmentCampus(Long orgId, Long id, Long campusId) {
        WecomDepartment row = departmentMapper.selectOne(new LambdaQueryWrapper<WecomDepartment>()
                .eq(WecomDepartment::getOrgId, orgId)
                .eq(WecomDepartment::getId, id).last("limit 1"));
        if (row == null) {
            throw new BizException("企微部门不存在，请先同步部门");
        }
        LocalDateTime now = LocalDateTime.now();
        Long targetCampusId = null;
        if (campusId != null && campusId > 0) {
            Campus campus = campusMapper.selectOne(new LambdaQueryWrapper<Campus>()
                    .eq(Campus::getOrgId, orgId)
                    .eq(Campus::getId, campusId).last("limit 1"));
            if (campus == null) {
                throw new BizException("校区不存在或不属于当前机构");
            }
            targetCampusId = campusId;
        }
        // 用 UpdateWrapper 显式 set null，避免 MyBatis-Plus 默认忽略 null 字段导致无法取消映射
        departmentMapper.update(null, new LambdaUpdateWrapper<WecomDepartment>()
                .eq(WecomDepartment::getOrgId, orgId)
                .eq(WecomDepartment::getId, row.getId())
                .set(WecomDepartment::getCampusId, targetCampusId)
                .set(WecomDepartment::getMappedAt, targetCampusId == null ? null : now)
                .set(WecomDepartment::getUpdatedAt, now));
        return departmentView(orgId);
    }

    private Map<String, Object> departmentView(Long orgId) {
        List<WecomDepartment> rows = departmentMapper.selectList(new LambdaQueryWrapper<WecomDepartment>()
                .eq(WecomDepartment::getOrgId, orgId));
        List<Campus> campuses = campusMapper.selectList(new LambdaQueryWrapper<Campus>()
                .eq(Campus::getOrgId, orgId));
        Map<Long, Campus> campusMap = new LinkedHashMap<>();
        for (Campus campus : campuses) {
            campusMap.put(campus.getId(), campus);
        }
        List<Map<String, Object>> items = departmentRows(rows, campusMap);
        long mappedCount = rows.stream().filter(row -> row.getCampusId() != null).count();
        LocalDateTime lastSyncedAt = rows.stream().map(WecomDepartment::getSyncedAt)
                .filter(Objects::nonNull).max(LocalDateTime::compareTo).orElse(null);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", rows.size());
        summary.put("mappedCount", mappedCount);
        summary.put("unmappedCount", rows.size() - mappedCount);
        summary.put("lastSyncedAt", lastSyncedAt);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("summary", summary);
        result.put("synced", !rows.isEmpty());
        return result;
    }

    private List<Map<String, Object>> departmentRows(List<WecomDepartment> rows, Map<Long, Campus> campusMap) {
        Map<Long, WecomDepartment> byId = new LinkedHashMap<>();
        for (WecomDepartment row : rows) {
            byId.put(row.getDeptId(), row);
        }
        Comparator<WecomDepartment> comparator = Comparator
                .comparingInt((WecomDepartment d) -> d.getOrderNo() == null ? 0 : d.getOrderNo())
                .thenComparingLong(d -> d.getDeptId() == null ? 0L : d.getDeptId());
        Map<Long, List<WecomDepartment>> children = new LinkedHashMap<>();
        List<WecomDepartment> roots = new ArrayList<>();
        for (WecomDepartment row : rows) {
            long parentId = row.getParentId() == null ? 0L : row.getParentId();
            if (parentId <= 0 || !byId.containsKey(parentId) || parentId == row.getDeptId()) {
                roots.add(row);
            } else {
                children.computeIfAbsent(parentId, key -> new ArrayList<>()).add(row);
            }
        }
        roots.sort(comparator);
        children.values().forEach(list -> list.sort(comparator));
        List<Map<String, Object>> result = new ArrayList<>();
        Set<Long> visited = new HashSet<>();
        for (WecomDepartment root : roots) {
            appendDepartmentRow(result, root, 0, "", children, campusMap, visited);
        }
        for (WecomDepartment row : rows) {
            if (!visited.contains(row.getDeptId())) {
                appendDepartmentRow(result, row, 0, "", children, campusMap, visited);
            }
        }
        return result;
    }

    private void appendDepartmentRow(List<Map<String, Object>> result, WecomDepartment row, int depth,
                                     String parentPath, Map<Long, List<WecomDepartment>> children,
                                     Map<Long, Campus> campusMap, Set<Long> visited) {
        if (row == null || row.getDeptId() == null || !visited.add(row.getDeptId())) {
            return;
        }
        String name = safe(row.getName());
        String path = parentPath.isEmpty() ? name : parentPath + " / " + name;
        Campus campus = row.getCampusId() == null ? null : campusMap.get(row.getCampusId());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", row.getId());
        view.put("deptId", row.getDeptId());
        view.put("name", name);
        view.put("parentId", row.getParentId() == null ? 0L : row.getParentId());
        view.put("orderNo", row.getOrderNo() == null ? 0 : row.getOrderNo());
        view.put("depth", depth);
        view.put("path", path);
        view.put("campusId", row.getCampusId());
        view.put("campusName", campus == null ? "" : safe(campus.getName()));
        view.put("mappedAt", row.getMappedAt());
        view.put("syncedAt", row.getSyncedAt());
        result.add(view);
        for (WecomDepartment child : children.getOrDefault(row.getDeptId(), List.of())) {
            appendDepartmentRow(result, child, depth + 1, path, children, campusMap, visited);
        }
    }

    private String memberDepartmentText(AddressMember member, Map<Long, WecomDepartment> departments,
                                        Map<Long, Campus> campusMap) {
        if (member.departmentIds() == null || member.departmentIds().isEmpty()) {
            return "";
        }
        List<String> names = new ArrayList<>();
        String campusName = "";
        for (Long deptId : member.departmentIds()) {
            WecomDepartment department = departments.get(deptId);
            if (department == null) {
                continue;
            }
            if (notBlank(department.getName()) && !names.contains(department.getName())) {
                names.add(department.getName());
            }
            if (campusName.isEmpty() && department.getCampusId() != null) {
                Campus campus = campusMap.get(department.getCampusId());
                if (campus != null && notBlank(campus.getName())) {
                    campusName = campus.getName();
                }
            }
        }
        if (names.isEmpty()) {
            return "";
        }
        String text = String.join("、", names);
        return campusName.isEmpty() ? text : text + " · " + campusName;
    }

    /**
     * 通讯录成员同步预览：手机号优先、姓名唯一兜底；仅自动建议未填写账号的员工，
     * 冲突 / 多员工命中同一成员 / 已填写但不一致均不自动覆盖。
     */
    public Map<String, Object> membersPreview(Long orgId) {
        WecomConfig config = requireConfig(orgId);
        if (standalone(config) && !providerManaged(config) && !notBlank(config.getAppSecret())) {
            throw new BizException(502, "当前为微信客服独立版，无法直接用独立版 Secret 读取企业微信通讯录；"
                    + "请在「渠道设置 → 对接配置」填写具备通讯录权限的「企业应用 Secret（用于读通讯录）」，或使用服务商代管同步");
        }
        AddressBookSnapshot snapshot = addressBookSnapshot(config);
        com.qiming.ai.entity.WecomProviderAuth previewAuth = providerManaged(config)
                ? providerTokenService.activeAuthByOrg(orgId) : null;
        List<AddressMember> members = snapshot.active();
        Map<Long, WecomDepartment> deptMap = new LinkedHashMap<>();
        for (WecomDepartment department : departmentMapper.selectList(new LambdaQueryWrapper<WecomDepartment>()
                .eq(WecomDepartment::getOrgId, orgId))) {
            deptMap.put(department.getDeptId(), department);
        }
        Map<Long, Campus> campusMap = new LinkedHashMap<>();
        for (Campus campus : campusMapper.selectList(new LambdaQueryWrapper<Campus>()
                .eq(Campus::getOrgId, orgId))) {
            campusMap.put(campus.getId(), campus);
        }
        List<SysUser> staff = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getStatus, "ACTIVE")
                .ne(SysUser::getRole, "PARENT")
                .ne(SysUser::getRole, "PLATFORM_ADMIN")
                .orderByAsc(SysUser::getId));
        Map<String, AddressMember> memberById = new LinkedHashMap<>();
        Map<String, List<AddressMember>> byMobile = new LinkedHashMap<>();
        Map<String, List<AddressMember>> byName = new LinkedHashMap<>();
        for (AddressMember member : members) {
            memberById.putIfAbsent(member.userId(), member);
            String mobileKey = normalizeMobileKey(member.mobile());
            if (notBlank(mobileKey)) {
                byMobile.computeIfAbsent(mobileKey, k -> new ArrayList<>()).add(member);
            }
            if (notBlank(member.name())) {
                byName.computeIfAbsent(member.name(), k -> new ArrayList<>()).add(member);
            }
        }
        Map<String, SysUser> boundByUserId = new LinkedHashMap<>();
        for (SysUser user : staff) {
            String bound = user.getWecomUserId() == null ? "" : user.getWecomUserId().trim();
            if (notBlank(bound)) {
                boundByUserId.putIfAbsent(bound, user);
            }
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (SysUser user : staff) {
            String current = user.getWecomUserId() == null ? "" : user.getWecomUserId().trim();
            String mobileKey = normalizeMobileKey(user.getPhone());
            List<AddressMember> mobileHits = notBlank(mobileKey)
                    ? byMobile.getOrDefault(mobileKey, List.of()) : List.of();
            List<AddressMember> nameHits = notBlank(user.getName())
                    ? byName.getOrDefault(user.getName().trim(), List.of()) : List.of();
            AddressMember suggestion = null;
            String suggestedBy = "";
            List<AddressMember> ambiguous = List.of();
            if (mobileHits.size() == 1) {
                suggestion = mobileHits.get(0);
                suggestedBy = "MOBILE";
            } else if (mobileHits.size() > 1) {
                List<AddressMember> narrowed = narrowByCampus(mobileHits, user.getCampusId(), deptMap, campusMap);
                if (narrowed.size() == 1) {
                    suggestion = narrowed.get(0);
                    suggestedBy = "MOBILE_CAMPUS";
                } else {
                    ambiguous = mobileHits;
                }
            } else if (nameHits.size() == 1) {
                suggestion = nameHits.get(0);
                suggestedBy = "NAME";
            } else if (nameHits.size() > 1) {
                List<AddressMember> narrowed = narrowByCampus(nameHits, user.getCampusId(), deptMap, campusMap);
                if (narrowed.size() == 1) {
                    suggestion = narrowed.get(0);
                    suggestedBy = "NAME_CAMPUS";
                } else {
                    ambiguous = nameHits;
                }
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("staffId", user.getId());
            item.put("staffName", safe(user.getName()));
            item.put("phone", safe(user.getPhone()));
            item.put("role", safe(user.getRole()));
            item.put("currentWecomUserId", current);
            item.put("suggestedWecomUserId", "");
            item.put("suggestedName", "");
            item.put("suggestedMobile", "");
            item.put("suggestedBy", "");
            List<Map<String, Object>> candidates = new ArrayList<>();
            String status;
            String reason;
            if (!current.isEmpty()) {
                AddressMember existing = memberById.get(current);
                MemberStatusInfo inactive = existing == null ? isInactiveMember(config, current, snapshot) : null;
                String currentCorp = providerManaged(config)
                        ? (previewAuth == null ? "" : safe(previewAuth.getAuthorizedCorpId()))
                        : safe(config.getCorpId());
                String boundCorp = safe(user.getWecomCorpId());
                boolean staleCorp = notBlank(currentCorp) && notBlank(boundCorp) && !currentCorp.equalsIgnoreCase(boundCorp);
                if (staleCorp) {
                    status = "INVALID_BINDING";
                    reason = "失效绑定：该企微账号绑定属于历史企业主体（" + boundCorp + "），请重新选择当前主体通讯录成员或清除绑定";
                    suggestion = null;
                } else if (existing != null) {
                    status = "SAME";
                    reason = "与通讯录成员一致";
                    suggestion = existing;
                    suggestedBy = "CURRENT";
                } else if (inactive != null) {
                    status = "INACTIVE";
                    reason = "已绑定企微成员" + memberStatusLabel(inactive.status()) + "（" + current + "）"
                            + (notBlank(inactive.name()) ? " · " + inactive.name() : "")
                            + "，请到「角色与员工」执行离职交接，并重新绑定或解绑企微账号";
                    suggestion = null;
                    item.put("inactive", true);
                    item.put("wecomStatus", inactive.status());
                    item.put("wecomStatusName", memberStatusLabel(inactive.status()));
                    item.put("inactiveName", inactive.name());
                } else if (suggestion != null && !suggestion.userId().equals(current)) {
                    status = "CONFLICT";
                    reason = "已填写账号与通讯录不一致（建议 " + suggestion.name() + " / " + suggestion.userId()
                            + "），未自动覆盖";
                    candidates.add(memberCandidate(suggestion, boundByUserId, deptMap, campusMap));
                } else if (!ambiguous.isEmpty()) {
                    status = "CONFLICT";
                    reason = "已填写账号且手机号/姓名匹配到多位成员，请人工确认";
                    for (AddressMember m : ambiguous) {
                        candidates.add(memberCandidate(m, boundByUserId, deptMap, campusMap));
                    }
                    suggestion = null;
                } else {
                    status = "INVALID_BINDING";
                    reason = "失效绑定：通讯录中不存在该成员（可能已离职、更换企微主体或不在应用可见范围），建议清除绑定后重新同步";
                    suggestion = null;
                }
            } else if (suggestion != null) {
                SysUser owner = boundByUserId.get(suggestion.userId());
                if (owner != null && !Objects.equals(owner.getId(), user.getId())) {
                    status = "CONFLICT";
                    reason = "匹配到的企微成员已被员工「" + safe(owner.getName()) + "」绑定";
                    candidates.add(memberCandidate(suggestion, boundByUserId, deptMap, campusMap));
                } else {
                    status = "AUTO";
                    reason = switch (suggestedBy) {
                        case "MOBILE" -> "手机号匹配";
                        case "MOBILE_CAMPUS" -> "手机号+校区匹配";
                        case "NAME_CAMPUS" -> "姓名+校区匹配";
                        default -> "姓名唯一匹配";
                    };
                }
            } else if (!ambiguous.isEmpty()) {
                status = "CONFLICT";
                reason = (mobileHits.size() > 1 ? "手机号" : "姓名") + "匹配到多位企微成员，请人工选择";
                for (AddressMember m : ambiguous) {
                    candidates.add(memberCandidate(m, boundByUserId, deptMap, campusMap));
                }
                suggestion = null;
            } else {
                status = "UNMATCHED";
                reason = "通讯录中未找到匹配成员，可手动选择";
            }
            item.put("status", status);
            item.put("reason", reason);
            if (suggestion != null) {
                item.put("suggestedWecomUserId", suggestion.userId());
                item.put("suggestedName", suggestion.name());
                item.put("suggestedMobile", suggestion.mobile());
                item.put("suggestedBy", suggestedBy);
                if (candidates.isEmpty()) {
                    candidates.add(memberCandidate(suggestion, boundByUserId, deptMap, campusMap));
                }
            }
            item.put("candidates", candidates);
            AddressMember campusMember = null;
            if (!current.isEmpty() && memberById.containsKey(current)) {
                campusMember = memberById.get(current);
            } else if (suggestion != null) {
                campusMember = suggestion;
            }
            CampusResolution campusResolution = resolveMemberCampus(campusMember, deptMap, campusMap);
            Campus currentCampus = user.getCampusId() == null ? null : campusMap.get(user.getCampusId());
            item.put("currentCampusId", user.getCampusId());
            item.put("currentCampusName", currentCampus == null ? "" : safe(currentCampus.getName()));
            item.put("suggestedCampusId", campusResolution.campusId());
            item.put("suggestedCampusName", campusResolution.campusName());
            item.put("campusStatus", campusResolution.status());
            item.put("campusReason", campusResolution.reason());
            items.add(item);
        }
        // 同一企微成员同时被多位员工填写时标记冲突，提醒人工处理
        Map<String, List<Map<String, Object>>> sameByMember = new LinkedHashMap<>();
        for (Map<String, Object> item : items) {
            if ("SAME".equals(item.get("status"))) {
                sameByMember.computeIfAbsent(String.valueOf(item.get("currentWecomUserId")),
                        k -> new ArrayList<>()).add(item);
            }
        }
        for (Map.Entry<String, List<Map<String, Object>>> entry : sameByMember.entrySet()) {
            if (entry.getValue().size() <= 1) {
                continue;
            }
            List<String> names = new ArrayList<>();
            for (Map<String, Object> item : entry.getValue()) {
                names.add(String.valueOf(item.get("staffName")));
            }
            for (Map<String, Object> item : entry.getValue()) {
                item.put("status", "CONFLICT");
                item.put("reason", "该企微成员（" + entry.getKey() + "）同时被多位员工绑定："
                        + String.join("、", names) + "，请人工确认");
            }
        }
        // 多位员工同时自动匹配到同一个企微成员时全部降级为冲突，避免重复绑定
        Map<String, List<Map<String, Object>>> autoByMember = new LinkedHashMap<>();
        for (Map<String, Object> item : items) {
            if ("AUTO".equals(item.get("status"))) {
                autoByMember.computeIfAbsent(String.valueOf(item.get("suggestedWecomUserId")),
                        k -> new ArrayList<>()).add(item);
            }
        }
        for (Map.Entry<String, List<Map<String, Object>>> entry : autoByMember.entrySet()) {
            if (entry.getValue().size() <= 1) {
                continue;
            }
            for (Map<String, Object> item : entry.getValue()) {
                item.put("status", "CONFLICT");
                item.put("reason", "多位员工同时匹配到同一企微成员（" + entry.getKey() + "），请人工确认");
            }
        }
        List<Map<String, Object>> memberViews = new ArrayList<>();
        for (AddressMember member : members) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("userId", member.userId());
            view.put("name", member.name());
            view.put("mobile", member.mobile());
            view.put("position", safe(member.position()));
            view.put("departmentText", memberDepartmentText(member, deptMap, campusMap));
            CampusResolution campusResolution = resolveMemberCampus(member, deptMap, campusMap);
            view.put("campusId", campusResolution.campusId());
            view.put("campusName", campusResolution.campusName());
            view.put("campusStatus", campusResolution.status());
            view.put("campusReason", campusResolution.reason());
            SysUser bound = boundByUserId.get(member.userId());
            view.put("boundStaffId", bound == null ? null : bound.getId());
            view.put("boundStaffName", bound == null ? "" : safe(bound.getName()));
            memberViews.add(view);
        }
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("staffCount", items.size());
        counts.put("memberCount", members.size());
        counts.put("autoCount", countMemberSyncStatus(items, "AUTO"));
        counts.put("sameCount", countMemberSyncStatus(items, "SAME"));
        counts.put("conflictCount", countMemberSyncStatus(items, "CONFLICT"));
        counts.put("unmatchedCount", countMemberSyncStatus(items, "UNMATCHED"));
        counts.put("keepCount", countMemberSyncStatus(items, "KEEP"));
        counts.put("invalidBindingCount", countMemberSyncStatus(items, "INVALID_BINDING"));
        counts.put("inactiveCount", countMemberSyncStatus(items, "INACTIVE"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("members", memberViews);
        result.put("summary", counts);
        result.put("mobileAvailable", members.stream().anyMatch(m -> notBlank(m.mobile())));
        com.qiming.ai.entity.WecomCustomerConfig customerConfig = customerConfigMapper.selectOne(new LambdaQueryWrapper<com.qiming.ai.entity.WecomCustomerConfig>()
                .eq(com.qiming.ai.entity.WecomCustomerConfig::getOrgId, orgId).last("limit 1"));
        boolean provider = providerManaged(config);
        String wcCorp = safe(config.getCorpId()).trim();
        String customerCorp = customerConfig == null ? "" : safe(customerConfig.getCorpId()).trim();
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("corpId", provider ? (previewAuth == null ? "" : safe(previewAuth.getAuthorizedCorpId())) : wcCorp);
        source.put("configLocation", "渠道设置 → 企业微信接入 / 对接配置");
        source.put("accessMode", accessMode(config));
        source.put("mode", mode(config));
        source.put("providerManaged", provider);
        source.put("credentialType", provider ? "PROVIDER_AUTH"
                : (notBlank(config.getAppSecret()) ? "APP_SECRET"
                : (standalone(config) ? "STANDALONE_SECRET" : "WECOM_SECRET")));
        source.put("customerCorpId", customerCorp);
        boolean mismatch = !provider && notBlank(wcCorp) && notBlank(customerCorp)
                && !wcCorp.equalsIgnoreCase(customerCorp);
        source.put("mismatch", mismatch);
        result.put("configSource", source);
        return result;
    }

    private Map<String, Object> memberCandidate(AddressMember member, Map<String, SysUser> boundByUserId,
                                                Map<Long, WecomDepartment> deptMap, Map<Long, Campus> campusMap) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("userId", member.userId());
        row.put("name", member.name());
        row.put("mobile", member.mobile());
        row.put("position", safe(member.position()));
        row.put("departmentText", memberDepartmentText(member, deptMap, campusMap));
        CampusResolution campusResolution = resolveMemberCampus(member, deptMap, campusMap);
        row.put("campusId", campusResolution.campusId());
        row.put("campusName", campusResolution.campusName());
        row.put("campusStatus", campusResolution.status());
        row.put("campusReason", campusResolution.reason());
        SysUser bound = boundByUserId.get(member.userId());
        row.put("boundStaffId", bound == null ? null : bound.getId());
        row.put("boundStaffName", bound == null ? "" : safe(bound.getName()));
        return row;
    }

    private int countMemberSyncStatus(List<Map<String, Object>> items, String status) {
        int count = 0;
        for (Map<String, Object> item : items) {
            if (status.equals(item.get("status"))) {
                count++;
            }
        }
        return count;
    }

    /**
     * 应用成员同步：overrides 为人工指定的 [{staffId, wecomUserId}]；
     * 其余唯一匹配（AUTO）自动写入；任何冲突都不会被自动覆盖。
     */
    public Map<String, Object> syncMembers(Long orgId, List<Map<String, Object>> overrides) {
        Map<String, Object> preview = membersPreview(orgId);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) preview.get("items");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> memberViews = (List<Map<String, Object>>) preview.get("members");
        Map<Long, Map<String, Object>> itemByStaff = new LinkedHashMap<>();
        for (Map<String, Object> item : items) {
            itemByStaff.put(((Number) item.get("staffId")).longValue(), item);
        }
        Set<String> memberIds = new LinkedHashSet<>();
        for (Map<String, Object> member : memberViews) {
            memberIds.add(String.valueOf(member.get("userId")));
        }
        Map<Long, String> original = new LinkedHashMap<>();
        Map<Long, String> finalMapping = new LinkedHashMap<>();
        for (Map<String, Object> item : items) {
            Long staffId = ((Number) item.get("staffId")).longValue();
            String current = safe(String.valueOf(item.get("currentWecomUserId"))).trim();
            original.put(staffId, current);
            finalMapping.put(staffId, current);
        }
        Map<Long, String> chosen = new LinkedHashMap<>();
        if (overrides != null) {
            for (Map<String, Object> raw : overrides) {
                if (raw == null) {
                    continue;
                }
                Long staffId = null;
                try {
                    staffId = raw.get("staffId") == null || String.valueOf(raw.get("staffId")).isBlank()
                            ? null : Long.valueOf(String.valueOf(raw.get("staffId")).trim());
                } catch (NumberFormatException ignored) {
                    // 非法 staffId 交给下面统一提示
                }
                String userId = raw.get("wecomUserId") == null ? ""
                        : String.valueOf(raw.get("wecomUserId")).trim();
                if (staffId == null) {
                    continue;
                }
                if (!itemByStaff.containsKey(staffId)) {
                    throw new BizException("所选员工不存在或已停用，请刷新后重试");
                }
                if (userId.isEmpty()) {
                    // 空字符串表示人工清除失效绑定
                    chosen.put(staffId, "");
                    continue;
                }
                if (!memberIds.contains(userId)) {
                    throw new BizException("所选企业微信成员不在当前通讯录中：" + userId);
                }
                chosen.put(staffId, userId);
            }
        }
        for (Map.Entry<Long, String> entry : chosen.entrySet()) {
            finalMapping.put(entry.getKey(), entry.getValue());
        }
        // 只拦截本次改动造成的重复绑定；历史遗留的重复绑定在预览中提示冲突，不阻塞其他员工同步
        Set<Long> changedStaff = new HashSet<>();
        for (Map.Entry<Long, String> entry : finalMapping.entrySet()) {
            if (!Objects.equals(original.get(entry.getKey()), entry.getValue())) {
                changedStaff.add(entry.getKey());
            }
        }
        Map<String, List<Long>> used = new LinkedHashMap<>();
        for (Map.Entry<Long, String> entry : finalMapping.entrySet()) {
            if (notBlank(entry.getValue())) {
                used.computeIfAbsent(entry.getValue(), k -> new ArrayList<>()).add(entry.getKey());
            }
        }
        for (Map.Entry<String, List<Long>> entry : used.entrySet()) {
            if (entry.getValue().size() <= 1) {
                continue;
            }
            if (entry.getValue().stream().noneMatch(changedStaff::contains)) {
                continue;
            }
            List<String> names = new ArrayList<>();
            for (Long staffId : entry.getValue()) {
                Map<String, Object> item = itemByStaff.get(staffId);
                names.add(item == null ? String.valueOf(staffId) : safe(String.valueOf(item.get("staffName"))));
            }
            throw new BizException("企业微信成员「" + entry.getKey() + "」不能同时绑定给多位员工："
                    + String.join("、", names));
        }
        int overrideUpdated = 0;
        int autoUpdated = 0;
        Set<String> reserved = new LinkedHashSet<>();
        for (String value : finalMapping.values()) {
            if (notBlank(value)) {
                reserved.add(value);
            }
        }
        for (Map.Entry<Long, String> entry : chosen.entrySet()) {
            String before = original.get(entry.getKey());
            if (!Objects.equals(before, entry.getValue())) {
                updateWecomUserId(orgId, entry.getKey(), entry.getValue());
                overrideUpdated++;
            }
        }
        for (Map<String, Object> item : items) {
            if (!"AUTO".equals(item.get("status"))) {
                continue;
            }
            Long staffId = ((Number) item.get("staffId")).longValue();
            if (chosen.containsKey(staffId)) {
                continue;
            }
            String candidate = safe(String.valueOf(item.get("suggestedWecomUserId"))).trim();
            if (candidate.isEmpty() || reserved.contains(candidate)) {
                continue;
            }
            updateWecomUserId(orgId, staffId, candidate);
            reserved.add(candidate);
            autoUpdated++;
        }
        int updated = overrideUpdated + autoUpdated;
        // 按最终企微成员绑定的部门→校区映射，同步员工校区；冲突/未映射不改动
        Map<String, Map<String, Object>> memberViewById = new LinkedHashMap<>();
        for (Map<String, Object> member : memberViews) {
            memberViewById.put(String.valueOf(member.get("userId")), member);
        }
        int campusUpdated = 0;
        int campusUnchanged = 0;
        int campusSkipped = 0;
        int campusConflict = 0;
        for (Map.Entry<Long, String> entry : finalMapping.entrySet()) {
            String wecomUserId = entry.getValue();
            if (!notBlank(wecomUserId)) {
                continue;
            }
            Map<String, Object> memberView = memberViewById.get(wecomUserId);
            if (memberView == null) {
                campusSkipped++;
                continue;
            }
            String campusStatus = String.valueOf(memberView.get("campusStatus"));
            if ("CONFLICT".equals(campusStatus)) {
                campusConflict++;
                continue;
            }
            Object rawCampusId = memberView.get("campusId");
            if (!"OK".equals(campusStatus) || !(rawCampusId instanceof Number campusNumber)) {
                campusSkipped++;
                continue;
            }
            long targetCampusId = campusNumber.longValue();
            Map<String, Object> item = itemByStaff.get(entry.getKey());
            Object rawCurrent = item == null ? null : item.get("currentCampusId");
            Long currentCampusId = rawCurrent instanceof Number currentNumber ? currentNumber.longValue() : null;
            if (currentCampusId != null && currentCampusId == targetCampusId) {
                campusUnchanged++;
                continue;
            }
            userMapper.update(null, new LambdaUpdateWrapper<SysUser>()
                    .eq(SysUser::getOrgId, orgId)
                    .eq(SysUser::getId, entry.getKey())
                    .set(SysUser::getCampusId, targetCampusId));
            campusUpdated++;
        }
        LoginUser operator = UserContext.current();
        Long operatorId = operator == null ? null : operator.id();
        log.info("wecom member sync org={} operator={} autoUpdated={} overrideUpdated={} campusUpdated={} campusConflict={}",
                orgId, operatorId, autoUpdated, overrideUpdated, campusUpdated, campusConflict);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("autoUpdated", autoUpdated);
        result.put("overrideUpdated", overrideUpdated);
        result.put("updated", updated);
        result.put("campusUpdated", campusUpdated);
        result.put("campusUnchanged", campusUnchanged);
        result.put("campusSkipped", campusSkipped);
        result.put("campusConflict", campusConflict);
        StringBuilder message = new StringBuilder();
        if (updated == 0) {
            message.append("没有需要更新的企业微信成员账号");
        } else {
            message.append("同步完成：自动匹配 ").append(autoUpdated).append(" 人，手动指定 ").append(overrideUpdated).append(" 人");
        }
        if (campusUpdated > 0) {
            message.append("，按部门映射更新校区 ").append(campusUpdated).append(" 人");
        }
        if (campusConflict > 0) {
            message.append("，").append(campusConflict).append(" 人所属部门映射到多个校区未自动修改");
        }
        result.put("message", message.toString());
        return result;
    }

    /**
     * 按已配置的部门→校区映射，批量更新已绑定企微成员的平台员工校区；
     * 主部门映射优先，多部门映射冲突或未映射时不改动并返回明细。
     */
    public Map<String, Object> applyStaffCampus(Long orgId) {
        WecomConfig config = requireConfig(orgId);
        if (standalone(config) && !providerManaged(config) && !notBlank(config.getAppSecret())) {
            throw new BizException(502, "当前为微信客服独立版，无法直接用独立版 Secret 读取企业微信部门；"
                    + "请在「渠道设置 → 对接配置」填写具备通讯录权限的「企业应用 Secret（用于读通讯录）」，或使用服务商代管同步");
        }
        List<AddressMember> members = addressBookMembers(config);
        Map<String, AddressMember> memberById = new LinkedHashMap<>();
        for (AddressMember member : members) {
            memberById.put(member.userId(), member);
        }
        Map<Long, WecomDepartment> deptMap = departmentMap(orgId);
        Map<Long, Campus> campusMap = campusMap(orgId);
        List<SysUser> staff = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getStatus, "ACTIVE")
                .ne(SysUser::getRole, "PARENT")
                .ne(SysUser::getRole, "PLATFORM_ADMIN")
                .orderByAsc(SysUser::getId));
        int updated = 0;
        int unchanged = 0;
        int skipped = 0;
        int conflict = 0;
        List<Map<String, Object>> changed = new ArrayList<>();
        List<Map<String, Object>> conflicts = new ArrayList<>();
        for (SysUser user : staff) {
            String wecomUserId = safe(user.getWecomUserId()).trim();
            if (wecomUserId.isEmpty()) {
                continue;
            }
            AddressMember member = memberById.get(wecomUserId);
            if (member == null) {
                skipped++;
                continue;
            }
            CampusResolution resolution = resolveMemberCampus(member, deptMap, campusMap);
            if ("CONFLICT".equals(resolution.status())) {
                conflict++;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("staffId", user.getId());
                row.put("staffName", safe(user.getName()));
                row.put("wecomUserId", wecomUserId);
                row.put("reason", resolution.reason());
                conflicts.add(row);
                continue;
            }
            if (!"OK".equals(resolution.status()) || resolution.campusId() == null) {
                skipped++;
                continue;
            }
            if (Objects.equals(user.getCampusId(), resolution.campusId())) {
                unchanged++;
                continue;
            }
            Campus oldCampus = user.getCampusId() == null ? null : campusMap.get(user.getCampusId());
            userMapper.update(null, new LambdaUpdateWrapper<SysUser>()
                    .eq(SysUser::getOrgId, orgId)
                    .eq(SysUser::getId, user.getId())
                    .set(SysUser::getCampusId, resolution.campusId()));
            updated++;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("staffId", user.getId());
            row.put("staffName", safe(user.getName()));
            row.put("wecomUserId", wecomUserId);
            row.put("oldCampusId", user.getCampusId());
            row.put("oldCampusName", oldCampus == null ? "" : safe(oldCampus.getName()));
            row.put("newCampusId", resolution.campusId());
            row.put("newCampusName", resolution.campusName());
            row.put("reason", resolution.reason());
            changed.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("updated", updated);
        result.put("unchanged", unchanged);
        result.put("skipped", skipped);
        result.put("conflict", conflict);
        result.put("changed", changed);
        result.put("conflicts", conflicts);
        result.put("message", "员工校区同步完成：更新 " + updated + " 人，已一致 " + unchanged
                + " 人，未映射/未匹配跳过 " + skipped + " 人"
                + (conflict > 0 ? "，多校区冲突 " + conflict + " 人（未修改）" : ""));
        return result;
    }

    private void updateWecomUserId(Long orgId, Long staffId, String wecomUserId) {
        WecomConfig config = config(orgId);
        String corpId = "";
        if (config != null) {
            if (providerManaged(config)) {
                com.qiming.ai.entity.WecomProviderAuth auth = providerTokenService.activeAuthByOrg(orgId);
                corpId = auth == null ? "" : safe(auth.getAuthorizedCorpId());
            } else {
                corpId = safe(config.getCorpId());
            }
        }
        userMapper.update(null, new LambdaUpdateWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getId, staffId)
                .set(SysUser::getWecomUserId, wecomUserId)
                .set(SysUser::getWecomCorpId, notBlank(wecomUserId) ? corpId : ""));
    }

    private final Map<String, String> memberNameCache = new ConcurrentHashMap<>();

    private String memberName(String token, String userId) {
        if (memberNameCache.containsKey(userId)) {
            return memberNameCache.get(userId);
        }
        try {
            String url = API + "/user/get?access_token=" + encode(token) + "&userid=" + encode(userId);
            JsonNode data = request(url, null);
            String name = data.path("name").asText(userId);
            memberNameCache.put(userId, name);
            return name;
        } catch (Exception e) {
            return userId;
        }
    }

    // ---------------- 会话分配 ----------------

    public Map<String, Object> serviceState(Long orgId, String openKfId, String externalUserId) {
        WecomConfig config = requireConfig(orgId);
        if (standalone(config)) {
            // 独立版没有企微 service_state 接口，直接返回本平台内转人工状态
            return platformState(orgId, externalUserId, openKfId);
        }
        String token = accessToken(config);
        ObjectNode body = objectMapper.createObjectNode();
        body.put("open_kfid", openKfId);
        body.put("external_userid", externalUserId);
        JsonNode data = callPost(token, "/kf/service_state/get", body);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("serviceState", data.path("service_state").asInt(0));
        String servicer = data.path("servicer_userid").asText("");
        view.put("servicerUserId", servicer);
        view.put("servicerName", notBlank(servicer) ? memberName(token, servicer) : "");
        view.put("stateText", stateText(data.path("service_state").asInt(0)));
        return view;
    }

    public void transfer(Long orgId, String openKfId, String externalUserId, String servicerUserId) {
        if (!notBlank(externalUserId) || !notBlank(servicerUserId)) {
            throw new BizException("请选择要转接的接待人员");
        }
        WecomConfig config = requireConfig(orgId);
        if (standalone(config)) {
            // 独立版无企微转接接口：把传入值按本平台坐席 ID 处理，走平台内分配
            Long agentId;
            try {
                agentId = Long.valueOf(servicerUserId.trim());
            } catch (NumberFormatException e) {
                throw new BizException("独立版请选择本平台坐席进行分配");
            }
            assignHandoff(orgId, externalUserId, openKfId, agentId);
            return;
        }
        String token = accessToken(config);
        ObjectNode body = objectMapper.createObjectNode();
        body.put("open_kfid", openKfId);
        body.put("external_userid", externalUserId);
        body.put("service_state", 3);
        body.put("servicer_userid", servicerUserId);
        JsonNode data = callPost(token, "/kf/service_state/trans", body);
        // 平台主动 trans 不会推送 session_status_change 事件，成功后在本地同步人工接待状态
        WecomConversation conversation = findConversation(orgId, externalUserId, openKfId);
        if (conversation == null) {
            conversation = findConversation(orgId, externalUserId, "");
        }
        SysUser staff = mapServicerToStaff(orgId, servicerUserId, "");
        if (conversation != null) {
            applyWecomHumanAssigned(conversation, servicerUserId, staff == null ? null : staff.getId());
        }
        sendHandoffPrompt(token, orgId, config, openKfId, externalUserId, data.path("msg_code").asText(""), 3);
    }

    /** 查询会话当前接待状态；接口不可用时返回 null，不阻断自动回复 */
    private Integer serviceStateValue(String token, String openKfId, String externalUserId) {
        if (!notBlank(openKfId) || !notBlank(externalUserId)) {
            return null;
        }
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("open_kfid", openKfId);
            body.put("external_userid", externalUserId);
            JsonNode data = callPost(token, "/kf/service_state/get", body);
            return data.path("service_state").asInt(0);
        } catch (Exception e) {
            log.debug("wecom service state skipped external={} kf={}: {}", externalUserId, openKfId, e.getMessage());
            return null;
        }
    }

    /**
     * 联合版自动转人工（按修正方案）：
     * 1. 实时拉取接待人员列表，候选 = status==0（接待中）且个人账号且能映射到本机构在职员工；
     * 2. 线索负责人在候选内优先；否则按 handoffStrategy（轮询 / 人工接待中会话数最少）选择；
     * 3. 候选为空：有接待人员 → 转待接入池 state=2；完全没配接待人员 → 平台内转人工（不调用 trans(2)）；
     * 4. trans(state=3, servicer_userid) 成功后立刻在本地写 handoff_status=HUMAN、assigned_agent_id、
     *    handoff_servicer_userid；失败后重查 service_state 分类处理，再尝试下一个候选；
     * 5. trans 返回的 msg_code 在开启配置时给家长发送转接提示。
     */
    private WecomHandoffResult autoTransferToHuman(String token, Long orgId, String openKfId,
                                                   String externalUserId, WecomConversation conversation,
                                                   Lead boundLead, String parentMessage) {
        if (!notBlank(openKfId) || !notBlank(externalUserId)) {
            return WecomHandoffResult.none();
        }
        List<Map<String, Object>> list;
        try {
            list = servicers(orgId, openKfId, true);
        } catch (Exception e) {
            // 接待人员接口未开通（48002）或临时失败时，无法判断是否有企微接待人员；
            // 为避免会话卡在无人处理的状态，统一降级为平台内转人工（平台坐席可通过 API 回复）
            log.warn("wecom auto handoff servicer list failed org={} kf={}, fallback to platform handoff: {}",
                    orgId, openKfId, e.getMessage());
            Long agentId = platformHandoff(orgId, conversation, openKfId, externalUserId, boundLead,
                    parentMessage, "联合版接待人员接口不可用，转平台内人工");
            return new WecomHandoffResult(true, true, agentId);
        }
        // 机构没有配置任何接待人员：默认走平台内转人工，绝不调用 trans(2) 进入无法用 API 回复的待接入池
        if (list.isEmpty()) {
            Long agentId = platformHandoff(orgId, conversation, openKfId, externalUserId, boundLead,
                    parentMessage, "联合版无接待人员，转平台内人工");
            return new WecomHandoffResult(true, true, agentId);
        }
        // 候选池：只保留「接待中（status=0）」的个人接待人员，且能映射到本机构在职员工
        List<ServicerCandidate> candidates = new ArrayList<>();
        for (Map<String, Object> item : list) {
            String userId = Objects.toString(item.get("userId"), "");
            if (!notBlank(userId) || userId.startsWith("dept:")) {
                continue;
            }
            if (statusInt(item.get("status")) != 0) {
                continue;
            }
            SysUser staff = mapServicerToStaff(orgId, userId, Objects.toString(item.get("name"), ""));
            if (staff == null) {
                log.warn("wecom servicer unmapped to active staff, skipped org={} kf={} servicer={}",
                        orgId, openKfId, userId);
                continue;
            }
            candidates.add(new ServicerCandidate(userId, staff));
        }
        WecomConfig config = config(orgId);
        Long ownerId = boundLead == null ? null : boundLead.getOwnerId();
        synchronized (handoffAssignLock) {
            List<ServicerCandidate> remaining = new ArrayList<>(candidates);
            // 1) 线索负责人优先（必须同时在候选池里）
            if (ownerId != null) {
                ServicerCandidate ownerCandidate = null;
                for (ServicerCandidate candidate : remaining) {
                    if (Objects.equals(candidate.staff().getId(), ownerId)) {
                        ownerCandidate = candidate;
                        break;
                    }
                }
                if (ownerCandidate != null) {
                    remaining.remove(ownerCandidate);
                    WecomHandoffResult ownerResult = tryAssignServicer(token, orgId, config, conversation,
                            openKfId, externalUserId, ownerCandidate, false);
                    if (ownerResult != null) {
                        return ownerResult;
                    }
                }
            }
            // 2) 按配置策略（轮询 / 当前人工接待中会话数最少）依次尝试候选
            while (!remaining.isEmpty()) {
                List<SysUser> staffPool = remaining.stream().map(ServicerCandidate::staff).toList();
                Long chosenId = pickHandoffAgent(orgId, staffPool, false, true);
                ServicerCandidate chosen = remaining.stream()
                        .filter(candidate -> Objects.equals(candidate.staff().getId(), chosenId))
                        .findFirst().orElse(remaining.get(0));
                remaining.remove(chosen);
                WecomHandoffResult result = tryAssignServicer(token, orgId, config, conversation,
                        openKfId, externalUserId, chosen, true);
                if (result != null) {
                    return result;
                }
            }
            // 3) 候选为空或全部 trans 失败：有接待人员时转入待接入池等待企微接待人员接入
            boolean poolOk = transferToPool(token, orgId, openKfId, externalUserId, conversation);
            return new WecomHandoffResult(poolOk, false, null);
        }
    }

    /**
     * 尝试把会话 trans 到指定接待人员；成功写入本地状态并返回结果；
     * 失败时重查 service_state：状态已是 3 同步已有接待人员并返回，状态 4 会话已结束返回 null 不再重试，
     * 其它情况返回 null 交给调用方尝试下一个候选。
     */
    private WecomHandoffResult tryAssignServicer(String token, Long orgId, WecomConfig config,
                                                 WecomConversation conversation, String openKfId,
                                                 String externalUserId, ServicerCandidate candidate,
                                                 boolean updateCursor) {
        // 联合版：send_msg 在 trans 转人工后会被企微限制（95018），且不支持 business_card，
        // 因此在转人工前先发送引导语 + 员工二维码（仅 cardOnHandoff 开启时）
        boolean autoCardSent = maybeAutoSendCardBeforeWecomHandoff(orgId, conversation, openKfId,
                externalUserId, candidate.staff().getId());
        ObjectNode body = objectMapper.createObjectNode();
        body.put("open_kfid", openKfId);
        body.put("external_userid", externalUserId);
        body.put("service_state", 3);
        body.put("servicer_userid", candidate.wecomUserId());
        JsonNode data;
        try {
            data = callPost(token, "/kf/service_state/trans", body);
        } catch (Exception e) {
            ServiceStateInfo state = fetchServiceState(token, openKfId, externalUserId);
            int code = state == null ? -1 : state.state();
            if (code == 3) {
                // 已被其它接待人员抢先接入：直接同步实际接待人员，不再盲目重试
                String actualServicer = notBlank(state.servicerUserId()) ? state.servicerUserId() : candidate.wecomUserId();
                SysUser actualStaff = mapServicerToStaff(orgId, actualServicer, "");
                Long actualAgentId = actualStaff == null ? null : actualStaff.getId();
                if (actualAgentId != null && updateCursor) {
                    saveHandoffCursor(orgId, actualAgentId);
                }
                applyWecomHumanAssigned(conversation, actualServicer, actualAgentId);
                log.info("wecom auto handoff already taken org={} kf={} external={} servicer={} agent={}",
                        orgId, openKfId, externalUserId, actualServicer, actualAgentId);
                if (autoCardSent) {
                    touchReplyStatus(conversation.getId(), REPLY_PENDING);
                }
                return new WecomHandoffResult(true, false, actualAgentId);
            }
            if (code == 4) {
                log.warn("wecom auto handoff skipped, session already ended org={} kf={} external={}",
                        orgId, openKfId, externalUserId);
                clearWecomHumanHandoff(conversation.getId(), conversation);
                return new WecomHandoffResult(false, false, null);
            }
            log.warn("wecom auto handoff trans failed org={} kf={} external={} servicer={} state={}: {}",
                    orgId, openKfId, externalUserId, candidate.wecomUserId(), code, e.getMessage());
            return null;
        }
        if (updateCursor) {
            saveHandoffCursor(orgId, candidate.staff().getId());
        }
        applyWecomHumanAssigned(conversation, candidate.wecomUserId(), candidate.staff().getId());
        String msgCode = data.path("msg_code").asText("");
        sendHandoffPrompt(token, orgId, config, openKfId, externalUserId, msgCode, 3);
        log.info("wecom auto handoff transferred org={} kf={} external={} servicer={} agent={}",
                orgId, openKfId, externalUserId, candidate.wecomUserId(), candidate.staff().getId());
        if (autoCardSent) {
            touchReplyStatus(conversation.getId(), REPLY_PENDING);
        }
        return new WecomHandoffResult(true, false, candidate.staff().getId());
    }

    /** 转入待接入池（只在机构确实配置了接待人员但当前无人可派时使用） */
    private boolean transferToPool(String token, Long orgId, String openKfId,
                                   String externalUserId, WecomConversation conversation) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("open_kfid", openKfId);
        body.put("external_userid", externalUserId);
        body.put("service_state", 2);
        try {
            JsonNode data = callPost(token, "/kf/service_state/trans", body);
            WecomConfig config = config(orgId);
            sendHandoffPrompt(token, orgId, config, openKfId, externalUserId,
                    data.path("msg_code").asText(""), 2);
            log.info("wecom auto handoff transferred to pool org={} kf={} external={}",
                    orgId, openKfId, externalUserId);
            return true;
        } catch (Exception e) {
            ServiceStateInfo state = fetchServiceState(token, openKfId, externalUserId);
            if (state != null && state.state() == 3) {
                String servicer = state.servicerUserId();
                SysUser staff = mapServicerToStaff(orgId, servicer, "");
                Long agentId = staff == null ? null : staff.getId();
                applyWecomHumanAssigned(conversation, servicer, agentId);
                log.info("wecom auto handoff pool fallback found human org={} kf={} external={} servicer={}",
                        orgId, openKfId, externalUserId, servicer);
                return true;
            }
            log.warn("wecom auto handoff transfer pool failed org={} kf={} external={}: {}",
                    orgId, openKfId, externalUserId, e.getMessage());
            return false;
        }
    }

    private ServiceStateInfo fetchServiceState(String token, String openKfId, String externalUserId) {
        if (!notBlank(openKfId) || !notBlank(externalUserId)) {
            return null;
        }
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("open_kfid", openKfId);
            body.put("external_userid", externalUserId);
            JsonNode data = callPost(token, "/kf/service_state/get", body);
            return new ServiceStateInfo(data.path("service_state").asInt(0),
                    data.path("servicer_userid").asText(""));
        } catch (Exception e) {
            log.debug("wecom service state get failed external={} kf={}: {}", externalUserId, openKfId, e.getMessage());
            return null;
        }
    }

    /** 联合版 trans 成功后立刻在本地写入人工接待状态（企微不会再推送事件，必须本地先落地） */
    private void applyWecomHumanAssigned(WecomConversation conversation, String servicerUserId, Long agentId) {
        if (conversation == null || conversation.getId() == null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        conversationMapper.update(null, new LambdaUpdateWrapper<WecomConversation>()
                .eq(WecomConversation::getId, conversation.getId())
                .set(WecomConversation::getHandoffStatus, HANDOFF_HUMAN)
                .set(WecomConversation::getAssignedAgentId, agentId)
                .set(WecomConversation::getHandoffServicerUserId, servicerUserId)
                .set(WecomConversation::getHandoffAt,
                        conversation.getHandoffAt() == null ? now : conversation.getHandoffAt())
                .set(WecomConversation::getClaimedAt, now)
                .set(WecomConversation::getClosedAt, null));
        conversation.setHandoffStatus(HANDOFF_HUMAN);
        conversation.setAssignedAgentId(agentId);
        conversation.setHandoffServicerUserId(servicerUserId);
        conversation.setHandoffAt(conversation.getHandoffAt() == null ? now : conversation.getHandoffAt());
        conversation.setClaimedAt(now);
        conversation.setClosedAt(null);
    }

    /** 清掉联合版企微侧人工接待状态，恢复 AI（不引入新的状态枚举，保持 HANDOFF_AI 原值） */
    private void clearWecomHumanHandoff(Long conversationId, WecomConversation conversation) {
        if (conversationId == null) {
            return;
        }
        conversationMapper.update(null, new LambdaUpdateWrapper<WecomConversation>()
                .eq(WecomConversation::getId, conversationId)
                .set(WecomConversation::getHandoffStatus, HANDOFF_AI)
                .set(WecomConversation::getAssignedAgentId, null)
                .set(WecomConversation::getHandoffServicerUserId, null)
                .set(WecomConversation::getHandoffAt, null)
                .set(WecomConversation::getClaimedAt, null)
                .set(WecomConversation::getClosedAt, null)
                .set(WecomConversation::getHandoffNote, ""));
        if (conversation != null) {
            conversation.setHandoffStatus(HANDOFF_AI);
            conversation.setAssignedAgentId(null);
            conversation.setHandoffServicerUserId(null);
            conversation.setHandoffAt(null);
            conversation.setClaimedAt(null);
            conversation.setClosedAt(null);
            conversation.setHandoffNote("");
        }
    }

    /** 依据企微接待人员 userid 映射到本机构在职员工：wecom_userid 精确匹配优先，姓名唯一匹配兜底并记 warning */
    private SysUser mapServicerToStaff(Long orgId, String servicerUserId, String fallbackName) {
        if (!notBlank(servicerUserId)) {
            return null;
        }
        String uid = servicerUserId.trim();
        List<SysUser> byUserId = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getWecomUserId, uid));
        List<SysUser> matched = byUserId.stream().filter(user -> agentEligible(user, orgId)).toList();
        if (matched.size() == 1) {
            return matched.get(0);
        }
        if (matched.size() > 1) {
            log.warn("wecom servicer wecom_userid duplicated org={} servicer={} count={}",
                    orgId, uid, matched.size());
            return matched.get(0);
        }
        if (!notBlank(fallbackName)) {
            return null;
        }
        String name = fallbackName.trim();
        if (name.isEmpty() || name.equals(uid) || name.startsWith("部门")) {
            return null;
        }
        List<SysUser> named = activeAgents(orgId, "SALES");
        List<SysUser> pool = new ArrayList<>(named);
        pool.addAll(activeAgents(orgId, "BOSS"));
        pool.addAll(activeAgents(orgId, "TEACHER"));
        List<SysUser> sameName = pool.stream()
                .filter(user -> name.equals(safe(user.getName()).trim()))
                .toList();
        if (sameName.size() == 1) {
            log.warn("wecom servicer mapped by name fallback org={} servicer={} name={} staff={}",
                    orgId, uid, name, sameName.get(0).getId());
            return sameName.get(0);
        }
        if (sameName.size() > 1) {
            log.warn("wecom servicer name ambiguous, skipped org={} servicer={} name={}",
                    orgId, uid, name);
        }
        return null;
    }

    /** 把选中的平台员工写回轮询游标（只对策略选择成功时调用，负责人优先不改游标） */
    private void saveHandoffCursor(Long orgId, Long chosenAgentId) {
        if (orgId == null || chosenAgentId == null) {
            return;
        }
        configMapper.update(null, new LambdaUpdateWrapper<WecomConfig>()
                .eq(WecomConfig::getOrgId, orgId)
                .set(WecomConfig::getHandoffLastAgentId, chosenAgentId));
    }

    /** 联合版 trans 返回 msg_code 时给家长发送转接提示语；失败只记日志不阻断转接 */
    private void sendHandoffPrompt(String token, Long orgId, WecomConfig config, String openKfId,
                                   String externalUserId, String msgCode, int targetState) {
        try {
            if (config == null || config.getHandoffPrompt() == null || config.getHandoffPrompt() == 0) {
                return;
            }
            if (!notBlank(msgCode)) {
                // trans 重复设置状态时企微可能不返回 msg_code，属于正常情况，跳过即可
                log.info("wecom handoff prompt skipped, msg_code empty org={} kf={} external={} state={}",
                        orgId, openKfId, externalUserId, targetState);
                return;
            }
            String text = targetState == 3 ? "已为您转接老师，请稍候～" : "已为您转接人工客服，请稍候～";
            ObjectNode body = objectMapper.createObjectNode();
            body.put("code", msgCode);
            body.put("msgtype", "text");
            body.putObject("text").put("content", text);
            JsonNode data = callPost(token, "/kf/send_msg_on_event", body);
            WecomMessage message = new WecomMessage();
            message.setOrgId(orgId);
            message.setExternalUserId(externalUserId);
            message.setOpenKfId(openKfId);
            message.setDirection("OUT");
            message.setMsgType("text");
            message.setContent(text);
            String msgId = data.path("msgid").asText("");
            message.setMsgId(msgId.isBlank() ? "handoff-" + UUID.randomUUID() : msgId);
            message.setAutoReply(0);
            message.setSendTime(LocalDateTime.now());
            message.setCreatedAt(LocalDateTime.now());
            messageMapper.insert(message);
            touchConversation(orgId, externalUserId, openKfId, text, message.getSendTime(), false);
        } catch (Exception e) {
            log.warn("wecom handoff prompt send failed org={} kf={} external={}: {}",
                    orgId, openKfId, externalUserId, e.getMessage());
        }
    }

    private int statusInt(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (Exception e) {
            return 1;
        }
    }

    private String stateText(int state) {
        return switch (state) {
            case 0 -> "未处理";
            case 1 -> "由智能助手接待";
            case 2 -> "待接入池排队中";
            case 3 -> "由人工接待";
            case 4 -> "已结束";
            default -> "未知";
        };
    }

    // ---------------- 独立版：平台内转人工闭环 ----------------

    /** 独立版平台坐席列表：本机构在职的招生顾问 / 校长 / 老师 */
    public List<Map<String, Object>> agents(Long orgId) {
        List<SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .in(SysUser::getRole, AGENT_ROLES)
                .orderByAsc(SysUser::getId));
        return users.stream().filter(user -> agentEligible(user, orgId)).map(user -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", user.getId());
            view.put("name", safe(user.getName()));
            view.put("role", safe(user.getRole()));
            view.put("roleLabel", roleLabel(user.getRole()));
            return view;
        }).toList();
    }

    /** 认领会话：当前登录坐席接管该会话，AI 暂停，状态变为人工接待中 */
    public Map<String, Object> claimHandoff(Long orgId, String externalUserId, String openKfId) {
        WecomConfig config = requireChatConfig(orgId);
        SysUser me = currentAgent(orgId);
        WecomConversation conversation = requireHandoffConversation(orgId, externalUserId, openKfId, config);
        ensurePlatformManagedHandoff(conversation);
        String status = currentHandoff(conversation);
        if (HANDOFF_HUMAN.equals(status) && conversation.getAssignedAgentId() != null
                && !conversation.getAssignedAgentId().equals(me.getId())) {
            SysUser other = userMapper.selectById(conversation.getAssignedAgentId());
            throw new BizException("该会话已由 " + (other == null ? "其他坐席" : safe(other.getName()))
                    + " 接待，可用「转交」改派");
        }
        LocalDateTime now = LocalDateTime.now();
        conversationMapper.update(null, new LambdaUpdateWrapper<WecomConversation>()
                .eq(WecomConversation::getId, conversation.getId())
                .set(WecomConversation::getHandoffStatus, HANDOFF_HUMAN)
                .set(WecomConversation::getAssignedAgentId, me.getId())
                .set(WecomConversation::getHandoffAt,
                        conversation.getHandoffAt() == null ? now : conversation.getHandoffAt())
                .set(WecomConversation::getClaimedAt, now)
                .set(WecomConversation::getClosedAt, null)
                .set(WecomConversation::getReplyStatus, REPLY_PENDING));
        log.info("wecom platform handoff claimed org={} external={} kf={} agent={}",
                orgId, externalUserId, openKfId, me.getId());
        return handoffView(orgId, conversationMapper.selectById(conversation.getId()));
    }

    /** 分配 / 转交：agentId 为空时转入待认领队列；指定坐席时直接进入人工接待 */
    @Transactional
    public Map<String, Object> assignHandoff(Long orgId, String externalUserId, String openKfId, Long agentId) {
        WecomConfig config = requireChatConfig(orgId);
        WecomConversation conversation = requireHandoffConversation(orgId, externalUserId, openKfId, config);
        ensurePlatformManagedHandoff(conversation);
        LocalDateTime now = LocalDateTime.now();
        String status;
        Long assignee = null;
        if (agentId == null) {
            status = HANDOFF_QUEUED;
        } else {
            SysUser target = userMapper.selectById(agentId);
            if (!agentEligible(target, orgId)) {
                throw new BizException("请选择本机构在职的招生顾问、校长或老师");
            }
            status = HANDOFF_HUMAN;
            assignee = target.getId();
        }
        conversationMapper.update(null, new LambdaUpdateWrapper<WecomConversation>()
                .eq(WecomConversation::getId, conversation.getId())
                .set(WecomConversation::getHandoffStatus, status)
                .set(WecomConversation::getAssignedAgentId, assignee)
                .set(WecomConversation::getHandoffAt,
                        conversation.getHandoffAt() == null ? now : conversation.getHandoffAt())
                .set(WecomConversation::getClaimedAt, assignee == null ? null : now)
                .set(WecomConversation::getClosedAt, null)
                .set(WecomConversation::getReplyStatus, REPLY_PENDING));
        log.info("wecom platform handoff assigned org={} external={} kf={} agent={} status={}",
                orgId, externalUserId, openKfId, assignee, status);
        return handoffView(orgId, conversationMapper.selectById(conversation.getId()));
    }

    /** 结束人工接待：会话保留在人工已结束状态，AI 继续暂停，直到手动交回 AI */
    @Transactional
    public Map<String, Object> closeHandoff(Long orgId, String externalUserId, String openKfId) {
        WecomConfig config = requireChatConfig(orgId);
        WecomConversation conversation = requireHandoffConversation(orgId, externalUserId, openKfId, config);
        ensurePlatformManagedHandoff(conversation);
        conversationMapper.update(null, new LambdaUpdateWrapper<WecomConversation>()
                .eq(WecomConversation::getId, conversation.getId())
                .set(WecomConversation::getHandoffStatus, HANDOFF_CLOSED)
                .set(WecomConversation::getClosedAt, LocalDateTime.now())
                .set(WecomConversation::getReplyStatus, REPLY_DONE));
        log.info("wecom platform handoff closed org={} external={} kf={}",
                orgId, externalUserId, openKfId);
        return handoffView(orgId, conversationMapper.selectById(conversation.getId()));
    }

    /** 交回 AI：清空人工接待信息，后续家长消息重新由 AI 自动回复 */
    @Transactional
    public Map<String, Object> resumeHandoff(Long orgId, String externalUserId, String openKfId) {
        WecomConfig config = requireChatConfig(orgId);
        WecomConversation conversation = requireHandoffConversation(orgId, externalUserId, openKfId, config);
        ensurePlatformManagedHandoff(conversation);
        conversationMapper.update(null, new LambdaUpdateWrapper<WecomConversation>()
                .eq(WecomConversation::getId, conversation.getId())
                .set(WecomConversation::getHandoffStatus, HANDOFF_AI)
                .set(WecomConversation::getAssignedAgentId, null)
                .set(WecomConversation::getHandoffServicerUserId, null)
                .set(WecomConversation::getHandoffAt, null)
                .set(WecomConversation::getClaimedAt, null)
                .set(WecomConversation::getClosedAt, null)
                .set(WecomConversation::getHandoffNote, ""));
        log.info("wecom platform handoff resumed AI org={} external={} kf={}",
                orgId, externalUserId, openKfId);
        return handoffView(orgId, conversationMapper.selectById(conversation.getId()));
    }

    /**
     * 独立版平台内转人工：AI 暂停，优先分配给线索负责人，其次在职招生顾问 / 校长；
     * 都没有时进入待认领队列，由平台坐席认领。返回分配到的坐席 id，未分配返回 null。
     */
    private Long platformHandoff(Long orgId, WecomConversation conversation, String openKfId,
                                 String externalUserId, Lead boundLead, String parentMessage, String reason) {
        if (conversation == null) {
            conversation = findConversation(orgId, externalUserId, openKfId);
        }
        if (conversation == null || conversation.getId() == null) {
            return null;
        }
        Long agentId = resolveHandoffAgent(orgId, openKfId, boundLead);
        LocalDateTime now = LocalDateTime.now();
        String brief = parentMessage == null ? "" : parentMessage.trim();
        if (brief.length() > 400) {
            brief = brief.substring(0, 400);
        }
        String status = agentId != null ? HANDOFF_HUMAN : HANDOFF_QUEUED;
        conversationMapper.update(null, new LambdaUpdateWrapper<WecomConversation>()
                .eq(WecomConversation::getId, conversation.getId())
                .set(WecomConversation::getHandoffStatus, status)
                .set(WecomConversation::getAssignedAgentId, agentId)
                .set(WecomConversation::getHandoffAt, now)
                .set(WecomConversation::getClaimedAt, agentId != null ? now : null)
                .set(WecomConversation::getClosedAt, null)
                .set(WecomConversation::getHandoffNote, brief)
                .set(WecomConversation::getReplyStatus, REPLY_PENDING));
        log.info("wecom platform handoff org={} external={} kf={} agent={} reason={}",
                orgId, externalUserId, openKfId, agentId, reason);
        maybeAutoSendCardAfterHandoff(orgId, conversation, openKfId, externalUserId, agentId);
        return agentId;
    }

    /**
     * 联合版转人工前自动发员工二维码：企微 trans(state=3) 之后接口不再允许 send_msg（95018），
     * 且联合版不支持 business_card，所以在 trans 之前（会话仍由 AI 接待、可发消息）发送引导语 + 员工二维码；
     * 独立版仍走转人工成功后的名片优先流程。返回本轮是否已发送或已存在二维码/名片。
     */
    private boolean maybeAutoSendCardBeforeWecomHandoff(Long orgId, WecomConversation conversation,
                                                        String openKfId, String externalUserId, Long agentId) {
        if (conversation == null || conversation.getId() == null || agentId == null) {
            return false;
        }
        WecomConfig config = config(orgId);
        if (config == null || standalone(config)
                || config.getCardOnHandoff() == null || config.getCardOnHandoff() != 1) {
            return false;
        }
        try {
            WecomMessage lastIn = latestInbound(orgId, externalUserId, openKfId);
            LocalDateTime lastInAt = lastIn == null ? null : messageTime(lastIn);
            if (lastInAt == null || !lastInAt.isAfter(LocalDateTime.now().minusHours(48))) {
                return false;
            }
            // 同一轮家长消息已经发过名片/二维码时不再重复发送，避免多候选重试重复发二维码
            if (cardOrQrSentSinceLastIn(orgId, externalUserId, openKfId, lastInAt)) {
                return true;
            }
            WecomConversation fresh = conversationMapper.selectById(conversation.getId());
            if (fresh == null) {
                return false;
            }
            sendCardLocked(orgId, config, fresh, openKfId, externalUserId, agentId, "AUTO", true, true);
            return true;
        } catch (Exception e) {
            log.warn("wecom auto qr on handoff skipped org={} external={} agent={}: {}",
                    orgId, externalUserId, agentId, e.getMessage());
            return false;
        }
    }

    /** 本轮家长消息之后是否已成功发过名片或员工二维码 */
    private boolean cardOrQrSentSinceLastIn(Long orgId, String externalUserId, String openKfId, LocalDateTime since) {
        if (since == null) {
            return false;
        }
        List<WecomMessage> outs = messageMapper.selectList(new LambdaQueryWrapper<WecomMessage>()
                .eq(WecomMessage::getOrgId, orgId)
                .eq(WecomMessage::getExternalUserId, externalUserId)
                .eq(WecomMessage::getDirection, "OUT")
                .eq(notBlank(openKfId), WecomMessage::getOpenKfId, openKfId)
                .ge(WecomMessage::getSendTime, since));
        for (WecomMessage message : outs) {
            if ("business_card".equals(message.getMsgType())) {
                return true;
            }
            if ("image".equals(message.getMsgType())
                    && safe(message.getContent()).startsWith("[企业微信二维码]")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 转人工成功后按配置自动发顾问企微名片（独立版发名片，联合版平台内兜底转人工时直接发员工二维码）；
     * 引导语 + 名片/二维码发送失败不影响转人工本身，保留日志与待人工回复状态。
     */
    private void maybeAutoSendCardAfterHandoff(Long orgId, WecomConversation conversation, String openKfId,
                                               String externalUserId, Long agentId) {
        if (conversation == null || conversation.getId() == null || agentId == null) {
            return;
        }
        WecomConfig cardConfig = config(orgId);
        if (cardConfig == null || cardConfig.getCardOnHandoff() == null || cardConfig.getCardOnHandoff() != 1) {
            return;
        }
        try {
            WecomConversation fresh = conversationMapper.selectById(conversation.getId());
            if (fresh != null) {
                sendCardLocked(orgId, cardConfig, fresh, openKfId, externalUserId,
                        agentId, "AUTO", true, true);
            }
        } catch (Exception e) {
            log.warn("wecom auto business card on handoff skipped org={} external={} agent={}: {}",
                    orgId, externalUserId, agentId, e.getMessage());
        } finally {
            // 名片属于接待前置动作，发完后会话继续保留「待人工回复」状态
            touchReplyStatus(conversation.getId(), REPLY_PENDING);
        }
    }

    /**
     * 自动分配规则：客服账号指定默认坐席（按 open_kfid 路由多客服分流）
     * → 线索负责人（须为本机构可接待员工）→ 在职招生顾问 → 校长；找不到进入待认领队列
     */
    private Long resolveHandoffAgent(Long orgId, String openKfId, Lead boundLead) {
        if (notBlank(openKfId)) {
            WecomKf kf = kfMapper.selectOne(new LambdaQueryWrapper<WecomKf>()
                    .eq(WecomKf::getOrgId, orgId)
                    .eq(WecomKf::getOpenKfId, openKfId)
                    .last("limit 1"));
            if (kf != null && kf.getHandoffAgentId() != null) {
                SysUser routed = userMapper.selectById(kf.getHandoffAgentId());
                if (agentEligible(routed, orgId)) {
                    return routed.getId();
                }
            }
        }
        if (boundLead != null && boundLead.getOwnerId() != null) {
            SysUser owner = userMapper.selectById(boundLead.getOwnerId());
            if (agentEligible(owner, orgId)) {
                return owner.getId();
            }
        }
        List<SysUser> pool = activeAgents(orgId, "SALES");
        if (pool.isEmpty()) {
            pool = activeAgents(orgId, "BOSS");
        }
        if (pool.isEmpty()) {
            return null;
        }
        return pickHandoffAgent(orgId, pool, true, false);
    }

    /** 本机构在职可接待的指定角色员工，按 id 升序 */
    private List<SysUser> activeAgents(Long orgId, String role) {
        List<SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getRole, role)
                .orderByAsc(SysUser::getId));
        return users.stream().filter(user -> agentEligible(user, orgId)).toList();
    }

    /**
     * 多坐席自动分配：按配置的策略从候选顾问中选一个
     * - ROUND_ROBIN：从上次分配到的坐席下一位开始轮流分配
     * - LEAST_ACTIVE：优先当前「人工接待中」会话数最少的坐席，数量相同时按轮询顺序打破平局
     * 选中的坐席会写回 wecom_config.handoff_last_agent_id 作为下次轮询游标。
     */
    private Long pickHandoffAgent(Long orgId, List<SysUser> candidates, boolean updateCursor,
                                  boolean byServicerUserid) {
        synchronized (handoffAssignLock) {
            WecomConfig fresh = configMapper.selectOne(new LambdaQueryWrapper<WecomConfig>()
                    .eq(WecomConfig::getOrgId, orgId).last("limit 1"));
            String strategy = fresh != null && notBlank(fresh.getHandoffStrategy())
                    ? fresh.getHandoffStrategy() : STRATEGY_LEAST_ACTIVE;
            Long lastId = fresh == null ? null : fresh.getHandoffLastAgentId();
            List<SysUser> rotated = rotateAfter(candidates, lastId);
            Long chosen;
            if (STRATEGY_ROUND_ROBIN.equalsIgnoreCase(strategy)) {
                chosen = rotated.get(0).getId();
            } else {
                Map<Long, Long> activeCounts = new HashMap<>();
                for (SysUser user : candidates) {
                    long count;
                    if (byServicerUserid) {
                        // 联合版：按企微 servicer userid 跨客服账号汇总人工接待中会话数（未映射员工的会话也计入其 userid）
                        String servicerUserId = safe(user.getWecomUserId()).trim();
                        count = servicerUserId.isEmpty() ? 0L : conversationMapper.selectCount(
                                new LambdaQueryWrapper<WecomConversation>()
                                        .eq(WecomConversation::getOrgId, orgId)
                                        .eq(WecomConversation::getHandoffStatus, HANDOFF_HUMAN)
                                        .eq(WecomConversation::getHandoffServicerUserId, servicerUserId));
                    } else {
                        count = conversationMapper.selectCount(new LambdaQueryWrapper<WecomConversation>()
                                .eq(WecomConversation::getOrgId, orgId)
                                .eq(WecomConversation::getHandoffStatus, HANDOFF_HUMAN)
                                .eq(WecomConversation::getAssignedAgentId, user.getId()));
                    }
                    activeCounts.put(user.getId(), count);
                }
                Long min = null;
                chosen = rotated.get(0).getId();
                // rotated 已按「上次坐席的下一位」排好序，数量相同时天然按轮询顺序打破平局
                for (SysUser user : rotated) {
                    long count = activeCounts.getOrDefault(user.getId(), 0L);
                    if (min == null || count < min) {
                        min = count;
                        chosen = user.getId();
                    }
                }
            }
            if (updateCursor) {
                if (fresh != null && fresh.getId() != null) {
                    configMapper.update(null, new LambdaUpdateWrapper<WecomConfig>()
                            .eq(WecomConfig::getId, fresh.getId())
                            .set(WecomConfig::getHandoffLastAgentId, chosen));
                } else {
                    configMapper.update(null, new LambdaUpdateWrapper<WecomConfig>()
                            .eq(WecomConfig::getOrgId, orgId)
                            .set(WecomConfig::getHandoffLastAgentId, chosen));
                }
            }
            return chosen;
        }
    }

    /** 把候选列表旋转为「上次分配坐席的下一位排在最前」，上次坐席不在列表时从第一个开始 */
    private List<SysUser> rotateAfter(List<SysUser> candidates, Long lastId) {
        if (candidates.size() <= 1 || lastId == null) {
            return candidates;
        }
        int start = 0;
        for (int i = 0; i < candidates.size(); i++) {
            if (lastId.equals(candidates.get(i).getId())) {
                start = (i + 1) % candidates.size();
                break;
            }
        }
        List<SysUser> rotated = new ArrayList<>(candidates.size());
        rotated.addAll(candidates.subList(start, candidates.size()));
        rotated.addAll(candidates.subList(0, start));
        return rotated;
    }

    private boolean agentEligible(SysUser user, Long orgId) {
        if (user == null || !Objects.equals(user.getOrgId(), orgId)) {
            return false;
        }
        if (!AGENT_ROLES.contains(safe(user.getRole()))) {
            return false;
        }
        String status = user.getStatus();
        return status == null || status.isBlank() || "ACTIVE".equalsIgnoreCase(status);
    }

    private SysUser currentAgent(Long orgId) {
        Long userId = UserContext.userId();
        SysUser me = userId == null ? null : userMapper.selectById(userId);
        if (!agentEligible(me, orgId)) {
            throw new BizException("当前账号不是本机构可接待的坐席");
        }
        return me;
    }

    /**
     * 平台内转人工接口允许两种模式调用：
     * 独立版全量使用；联合版在「没有配置接待人员」时默认使用平台内转人工。
     * 联合版会话若正由企微接待人员接待（handoff_servicer_userid 有值），禁止平台侧认领/转交/结束，避免和企微客户端抢会话。
     */
    private void ensurePlatformManagedHandoff(WecomConversation conversation) {
        if (conversation != null && notBlank(conversation.getHandoffServicerUserId())) {
            throw new BizException("该会话正由企业微信接待人员接待，请在企微客户端操作");
        }
    }

    private WecomConversation requireHandoffConversation(Long orgId, String externalUserId,
                                                         String openKfId, WecomConfig config) {
        if (!notBlank(externalUserId)) {
            throw new BizException("请选择会话");
        }
        String kfId = notBlank(openKfId) ? openKfId.trim() : safe(config.getOpenKfId());
        WecomConversation conversation = findConversation(orgId, externalUserId, kfId);
        if (conversation == null && notBlank(kfId)) {
            conversation = findConversation(orgId, externalUserId, "");
        }
        if (conversation == null) {
            throw new BizException("会话不存在或已失效，请先同步消息");
        }
        return conversation;
    }

    /** 独立版会话接待状态：沿用企微 service_state 的语义，方便兼容旧接口调用 */
    private Map<String, Object> platformState(Long orgId, String externalUserId, String openKfId) {
        WecomConfig config = config(orgId);
        String kfId = notBlank(openKfId) ? openKfId : (config == null ? "" : safe(config.getOpenKfId()));
        WecomConversation conversation = findConversation(orgId, externalUserId, kfId);
        String status = currentHandoff(conversation);
        int state = switch (status) {
            case HANDOFF_QUEUED -> 2;
            case HANDOFF_HUMAN -> 3;
            case HANDOFF_CLOSED -> 4;
            default -> 1;
        };
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("serviceState", state);
        view.put("handoffStatus", status);
        view.put("assignedAgentId", conversation == null ? null : conversation.getAssignedAgentId());
        view.put("servicerUserId", conversation == null || conversation.getAssignedAgentId() == null
                ? "" : String.valueOf(conversation.getAssignedAgentId()));
        view.put("servicerName", conversation == null ? "" : agentName(conversation.getAssignedAgentId()));
        view.put("stateText", switch (status) {
            case HANDOFF_QUEUED -> "待平台坐席认领";
            case HANDOFF_HUMAN -> "由平台坐席接待";
            case HANDOFF_CLOSED -> "人工接待已结束";
            default -> "由 AI 接待";
        });
        return view;
    }

    /** 坐席在待认领 / 已结束会话里直接回复时自动认领，把会话转为人工接待中 */
    private void claimOnManualReply(Long orgId, WecomConversation conversation) {
        try {
            if (conversation == null || conversation.getId() == null) {
                return;
            }
            if (notBlank(conversation.getHandoffServicerUserId())) {
                // 企微接待人员接待的会话不允许平台自动认领
                return;
            }
            String status = currentHandoff(conversation);
            if (!HANDOFF_QUEUED.equals(status) && !HANDOFF_CLOSED.equals(status)) {
                return;
            }
            Long userId = UserContext.userId();
            SysUser me = userId == null ? null : userMapper.selectById(userId);
            if (!agentEligible(me, orgId)) {
                return;
            }
            LocalDateTime now = LocalDateTime.now();
            conversationMapper.update(null, new LambdaUpdateWrapper<WecomConversation>()
                    .eq(WecomConversation::getId, conversation.getId())
                    .set(WecomConversation::getHandoffStatus, HANDOFF_HUMAN)
                    .set(WecomConversation::getAssignedAgentId, me.getId())
                    .set(WecomConversation::getHandoffAt,
                            conversation.getHandoffAt() == null ? now : conversation.getHandoffAt())
                    .set(WecomConversation::getClaimedAt, now)
                    .set(WecomConversation::getClosedAt, null));
            conversation.setHandoffStatus(HANDOFF_HUMAN);
            conversation.setAssignedAgentId(me.getId());
            conversation.setClaimedAt(now);
            log.info("wecom platform handoff auto claimed on reply org={} external={} agent={}",
                    orgId, conversation.getExternalUserId(), me.getId());
        } catch (Exception e) {
            log.warn("wecom manual reply auto claim failed: {}", e.getMessage());
        }
    }

    private Map<String, Object> handoffView(Long orgId, WecomConversation conversation) {
        Map<String, Object> view = new LinkedHashMap<>();
        String status = currentHandoff(conversation);
        view.put("handoffStatus", status);
        view.put("assignedAgentId", conversation == null ? null : conversation.getAssignedAgentId());
        view.put("assignedAgentName", conversation == null ? "" : agentName(conversation.getAssignedAgentId()));
        view.put("handoffAt", conversation == null ? null : conversation.getHandoffAt());
        view.put("claimedAt", conversation == null ? null : conversation.getClaimedAt());
        view.put("handoffNote", conversation == null ? "" : safe(conversation.getHandoffNote()));
        view.put("handoffServicerUserId", conversation == null ? "" : safe(conversation.getHandoffServicerUserId()));
        view.put("replyStatus", conversation == null ? null : conversation.getReplyStatus());
        return view;
    }

    /** 是否平台内人工接待：状态不是 AI 且没有企微接待人员 userid（联合版接待人员接待的会话由企微客户端操作） */
    private boolean isPlatformManagedHandoff(WecomConversation conversation) {
        return conversation != null
                && notBlank(conversation.getHandoffStatus())
                && !HANDOFF_AI.equals(conversation.getHandoffStatus())
                && !notBlank(conversation.getHandoffServicerUserId());
    }

    private String currentHandoff(WecomConversation conversation) {
        if (conversation == null || !notBlank(conversation.getHandoffStatus())) {
            return HANDOFF_AI;
        }
        return conversation.getHandoffStatus();
    }

    private String agentName(Long agentId) {
        if (agentId == null) {
            return "";
        }
        SysUser user = userMapper.selectById(agentId);
        return user == null ? "" : safe(user.getName());
    }

    private String roleLabel(String role) {
        return switch (safe(role)) {
            case "BOSS" -> "校长";
            case "SALES" -> "招生顾问";
            case "TEACHER" -> "老师";
            case "PLATFORM_ADMIN" -> "平台管理员";
            case "FINANCE" -> "财务";
            default -> safe(role);
        };
    }

    // ---------------- 微信客服（联合版 / 独立版）：企业微信名片 / 员工二维码 ----------------

    /** 发送前的页面校验与可选员工：48 小时窗口、48 小时名片冷却、5 条额度、员工配置 */
    public Map<String, Object> cardOptions(Long orgId, String externalUserId, String openKfId, Long staffId) {
        WecomConfig config = requireConfig(orgId);
        String kfId = notBlank(openKfId) ? openKfId.trim() : safe(config.getOpenKfId());
        if (!notBlank(kfId)) {
            throw new BizException("尚未配置客服账号 ID（open_kfid）");
        }
        WecomConversation conversation = requireCardConversation(orgId, externalUserId, kfId);
        if (notBlank(conversation.getOpenKfId())) {
            kfId = conversation.getOpenKfId();
        }
        LocalDateTime now = LocalDateTime.now();
        WecomMessage lastIn = latestInbound(orgId, externalUserId, kfId);
        LocalDateTime lastInAt = lastIn == null ? null : messageTime(lastIn);
        boolean withinWindow = lastInAt != null && lastInAt.isAfter(now.minusHours(48));
        LocalDateTime windowExpireAt = lastInAt == null ? null : lastInAt.plusHours(48);
        LocalDateTime lastCardAt = lastBusinessCardAt(orgId, externalUserId);
        boolean cardAvailable = lastCardAt == null || !lastCardAt.isAfter(now.minusHours(48));
        LocalDateTime cardCooldownUntil = cardAvailable || lastCardAt == null ? null : lastCardAt.plusHours(48);
        int used = withinWindow ? usedQuotaSince(orgId, externalUserId, kfId, lastInAt) : 0;
        int remaining = withinWindow ? Math.max(0, WECOM_TURN_MESSAGE_LIMIT - used) : 0;
        boolean qrFallback = config.getCardQrFallback() == null || config.getCardQrFallback() != 0;
        boolean cardSupported = standalone(config);
        SysUser staff = resolveCardAgent(orgId, kfId, conversation,
                boundLead(orgId, externalUserId), staffId);
        boolean staffCard = staff != null && notBlank(staff.getWecomUserId());
        boolean staffQr = staff != null && notBlank(staff.getWecomQrUrl());
        boolean canSendCard = cardSupported && withinWindow && remaining >= 1 && cardAvailable && staffCard;
        boolean canSendQr = withinWindow && remaining >= 1 && staffQr;
        boolean canSendAuto = canSendCard || (qrFallback && canSendQr);
        String recommendedMode = canSendCard ? "CARD" : (canSendQr ? "QR" : "");
        String blockReason = "";
        if (!withinWindow) {
            blockReason = "家长 48 小时内未主动发消息，暂不能发送名片或二维码";
        } else if (remaining < 1) {
            blockReason = "本轮 5 条消息额度已用完，需家长再发一条消息后才能继续发送";
        } else if (staff == null) {
            blockReason = "没有可用的接待员工，请先在「角色与员工」填写企业微信成员账号或上传名片二维码";
        } else if (!cardSupported && !staffQr) {
            blockReason = "联合版微信客服不支持企业微信名片消息，请先在「角色与员工」为员工上传名片二维码";
        } else if (!staffCard && !staffQr) {
            blockReason = "该员工未配置企业微信成员账号或名片二维码，请先在「角色与员工」补充";
        } else if (!canSendAuto && canSendQr) {
            blockReason = cardSupported
                    ? "48 小时内已发送过企业微信名片或未配置成员账号，自动发送不可用，可点击「仅发员工二维码」"
                    : "当前为联合版微信客服且已关闭二维码兜底，自动发送不可用，可点击「仅发员工二维码」";
        } else if (!canSendAuto && !canSendQr) {
            blockReason = cardSupported ? "48 小时内已发送过企业微信名片，需间隔 48 小时后才能再次发送"
                    : "当前无法发送员工二维码";
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("businessCardSupported", cardSupported);
        view.put("withinWindow", withinWindow);
        view.put("windowExpireAt", windowExpireAt);
        view.put("cardAvailable", cardAvailable);
        view.put("lastCardAt", lastCardAt);
        view.put("cardCooldownUntil", cardCooldownUntil);
        view.put("usedQuota", used);
        view.put("remainingQuota", remaining);
        view.put("quotaLimit", WECOM_TURN_MESSAGE_LIMIT);
        view.put("qrFallbackEnabled", qrFallback);
        view.put("guideText", staff == null ? "" : cardGuideText(config, staff));
        view.put("staff", staff == null ? null : cardStaffView(staff));
        view.put("staffOptions", cardStaffOptions(orgId));
        view.put("canSendCard", canSendCard);
        view.put("canSendQr", canSendQr);
        view.put("canSendAuto", canSendAuto);
        view.put("recommendedMode", recommendedMode);
        view.put("blockReason", blockReason);
        return view;
    }

    /** 手动发送企业微信名片（AUTO 名片优先，不可用/失败时按配置走员工二维码兜底；也支持仅发二维码） */
    public Map<String, Object> sendBusinessCard(Long orgId, String externalUserId, String openKfId,
                                                Long staffId, String mode) {
        WecomConfig config = requireConfig(orgId);
        String kfId = notBlank(openKfId) ? openKfId.trim() : safe(config.getOpenKfId());
        if (!notBlank(kfId)) {
            throw new BizException("尚未配置客服账号 ID（open_kfid）");
        }
        WecomConversation conversation = requireCardConversation(orgId, externalUserId, kfId);
        if (notBlank(conversation.getOpenKfId())) {
            kfId = conversation.getOpenKfId();
        }
        final String sendKfId = kfId;
        synchronized (conversationLock(orgId, sendKfId, externalUserId)) {
            WecomConversation fresh = conversationMapper.selectById(conversation.getId());
            if (fresh == null) {
                throw new BizException("会话不存在或已失效，请先同步消息");
            }
            claimOnManualReply(orgId, fresh);
            return sendCardLocked(orgId, config, fresh, sendKfId, externalUserId, staffId, mode, true, false);
        }
    }

    private WecomConversation requireCardConversation(Long orgId, String externalUserId, String kfId) {
        if (!notBlank(externalUserId)) {
            throw new BizException("请选择会话");
        }
        WecomConversation conversation = findConversation(orgId, externalUserId, kfId);
        if (conversation == null) {
            conversation = findConversation(orgId, externalUserId, "");
        }
        if (conversation == null) {
            throw new BizException("会话不存在或已失效，请先同步消息");
        }
        return conversation;
    }

    private Map<String, Object> sendCardLocked(Long orgId, WecomConfig config, WecomConversation conversation,
                                               String kfId, String externalUserId, Long staffId, String mode,
                                               boolean withGuide, boolean autoFlag) {
        LocalDateTime now = LocalDateTime.now();
        WecomMessage lastIn = latestInbound(orgId, externalUserId, kfId);
        LocalDateTime lastInAt = lastIn == null ? null : messageTime(lastIn);
        if (lastInAt == null || !lastInAt.isAfter(now.minusHours(48))) {
            throw new BizException("家长 48 小时内未主动发消息，暂不能发送企业微信名片或二维码");
        }
        int used = usedQuotaSince(orgId, externalUserId, kfId, lastInAt);
        int remaining = Math.max(0, WECOM_TURN_MESSAGE_LIMIT - used);
        if (remaining < 1) {
            throw new BizException("本轮 5 条消息额度已用完，需家长再发一条消息后才能继续发送");
        }
        String requestedMode = notBlank(mode) ? mode.trim().toUpperCase() : "AUTO";
        if (!List.of("AUTO", "CARD", "QR").contains(requestedMode)) {
            throw new BizException("发送方式只支持 AUTO / CARD / QR");
        }
        Lead boundLead = boundLead(orgId, externalUserId);
        SysUser staff = resolveCardAgent(orgId, kfId, conversation, boundLead, staffId);
        if (staff == null) {
            throw new BizException("没有可用的接待员工，请先在「角色与员工」填写企业微信成员账号或上传名片二维码");
        }
        boolean staffCard = notBlank(staff.getWecomUserId());
        boolean staffQr = notBlank(staff.getWecomQrUrl());
        boolean qrFallback = config.getCardQrFallback() == null || config.getCardQrFallback() != 0;
        boolean cardSupported = standalone(config);
        if (cardSupported) {
            if (!staffCard && !staffQr) {
                throw new BizException("该员工未配置企业微信成员账号或名片二维码，请先在「角色与员工」补充");
            }
            if ("CARD".equals(requestedMode) && !staffCard) {
                throw new BizException("该员工未配置企业微信成员账号，无法发送企业微信名片");
            }
            if ("QR".equals(requestedMode) && !staffQr) {
                throw new BizException("该员工未上传企业微信名片二维码，无法发送二维码");
            }
            if ("AUTO".equals(requestedMode) && !staffCard && !(qrFallback && staffQr)) {
                throw new BizException(staffQr
                        ? "该员工未配置企业微信成员账号，且已关闭二维码兜底；可点击「仅发员工二维码」"
                        : "该员工未配置企业微信成员账号或名片二维码");
            }
        } else {
            // 联合版微信客服 send_msg 不支持 business_card 消息类型，直接走员工二维码
            if ("CARD".equals(requestedMode)) {
                throw new BizException("当前为联合版微信客服，不支持企业微信名片消息，请发送员工二维码");
            }
            if (!staffQr) {
                throw new BizException("当前为联合版微信客服，请先在「角色与员工」为员工上传名片二维码");
            }
            if ("AUTO".equals(requestedMode) && !qrFallback) {
                throw new BizException("当前为联合版微信客服且已关闭二维码兜底，无法自动发送；可手动发送员工二维码");
            }
        }
        LocalDateTime lastCardAt = lastBusinessCardAt(orgId, externalUserId);
        boolean cardCooldown = lastCardAt != null && lastCardAt.isAfter(now.minusHours(48));
        if ("CARD".equals(requestedMode) && cardCooldown) {
            throw new BizException("48 小时内已发送过企业微信名片，需间隔 48 小时后才能再次发送");
        }
        String token = accessToken(config);
        String guideText = cardGuideText(config, staff);
        boolean guideSent = false;
        if (withGuide && notBlank(guideText) && remaining >= 2) {
            if (!qualityService.isBlocked(orgId, guideText)) {
                sendCardGuideMessage(token, orgId, kfId, externalUserId, guideText, autoFlag);
                guideSent = true;
                remaining--;
            } else {
                log.warn("wecom card guide blocked by risk word org={} staff={}", orgId, staff.getId());
            }
        }
        String cardError = null;
        String qrError = null;
        if (cardSupported
                && ("AUTO".equals(requestedMode) || "CARD".equals(requestedMode))
                && staffCard && !cardCooldown) {
            try {
                sendBusinessCardMessage(token, orgId, conversation, kfId, externalUserId, staff, autoFlag);
                return cardResult("CARD", guideSent, staff, "已发送 " + safe(staff.getName()) + " 的企业微信名片");
            } catch (Exception e) {
                cardError = e.getMessage();
                log.warn("wecom business card send failed org={} external={} staff={}: {}",
                        orgId, externalUserId, staff.getId(), cardError);
                if ("CARD".equals(requestedMode)) {
                    throw new BizException(notBlank(cardError) ? cardError : "发送企业微信名片失败");
                }
            }
        }
        if ("CARD".equals(requestedMode)) {
            throw new BizException(cardCooldown ? "48 小时内已发送过企业微信名片，需间隔 48 小时后才能再次发送"
                    : "该员工未配置企业微信成员账号");
        }
        boolean allowQr = "QR".equals(requestedMode) || ("AUTO".equals(requestedMode) && qrFallback);
        if (allowQr && staffQr && remaining >= 1) {
            try {
                sendCardQrMessage(token, orgId, kfId, externalUserId, staff, autoFlag);
                String why;
                if ("QR".equals(requestedMode) || !cardSupported) {
                    why = "已发送员工二维码";
                } else if (cardCooldown) {
                    why = "48 小时内已发过企业微信名片，已改发员工二维码";
                } else if (!staffCard) {
                    why = "该员工未配置企微成员账号，已发送员工二维码";
                } else {
                    why = "企微名片发送失败，已改发员工二维码" + (notBlank(cardError) ? "：" + cardError : "");
                }
                return cardResult("QR", guideSent, staff, why);
            } catch (Exception e) {
                log.warn("wecom card qr fallback failed org={} external={} staff={}: {}",
                        orgId, externalUserId, staff.getId(), e.getMessage());
                if ("QR".equals(requestedMode)) {
                    if (e instanceof BizException be) {
                        throw be;
                    }
                    throw new BizException("发送员工二维码失败：" + e.getMessage());
                }
                qrError = e.getMessage();
                cardError = (notBlank(cardError) ? cardError + "；" : "") + "二维码兜底失败：" + e.getMessage();
            }
        }
        if (!cardSupported) {
            throw new BizException(notBlank(qrError) ? "发送员工二维码失败：" + qrError : "当前无法发送员工二维码");
        }
        String reason;
        if (cardCooldown) {
            reason = "48 小时内已发送过企业微信名片，需间隔 48 小时后才能再次发送";
        } else if (!staffCard) {
            reason = qrFallback && staffQr ? "二维码兜底失败" : "该员工未配置企业微信成员账号";
        } else if (notBlank(cardError)) {
            reason = "发送企业微信名片失败：" + cardError;
        } else {
            reason = "当前无法发送企业微信名片或二维码";
        }
        throw new BizException(reason + (remaining < 1 ? "（本轮消息额度已用完）" : ""));
    }

    private Map<String, Object> cardResult(String sentMode, boolean guideSent, SysUser staff, String message) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sent", true);
        result.put("mode", sentMode);
        result.put("guideSent", guideSent);
        result.put("staffId", staff.getId());
        result.put("staffName", safe(staff.getName()));
        result.put("message", message);
        return result;
    }

    /** 选发名片的员工：指定员工 → 会话当前坐席 → 客服默认坐席 → 线索负责人 → 在职顾问/校长（配置了企微账号或二维码） */
    private SysUser resolveCardAgent(Long orgId, String openKfId, WecomConversation conversation,
                                     Lead boundLead, Long requestedStaffId) {
        if (requestedStaffId != null) {
            SysUser requested = userMapper.selectById(requestedStaffId);
            if (!agentEligible(requested, orgId)) {
                throw new BizException("请选择本机构在职的招生顾问、校长或老师");
            }
            return requested;
        }
        List<Long> priority = new ArrayList<>();
        if (conversation != null && conversation.getAssignedAgentId() != null) {
            priority.add(conversation.getAssignedAgentId());
        }
        if (notBlank(openKfId)) {
            WecomKf kf = kfMapper.selectOne(new LambdaQueryWrapper<WecomKf>()
                    .eq(WecomKf::getOrgId, orgId)
                    .eq(WecomKf::getOpenKfId, openKfId)
                    .last("limit 1"));
            if (kf != null && kf.getHandoffAgentId() != null) {
                priority.add(kf.getHandoffAgentId());
            }
        }
        if (boundLead != null && boundLead.getOwnerId() != null) {
            priority.add(boundLead.getOwnerId());
        }
        for (Long id : priority) {
            SysUser user = userMapper.selectById(id);
            if (agentEligible(user, orgId) && cardCapable(user)) {
                return user;
            }
        }
        List<SysUser> pool = activeAgents(orgId, "SALES").stream().filter(this::cardCapable).toList();
        if (pool.isEmpty()) {
            pool = activeAgents(orgId, "BOSS").stream().filter(this::cardCapable).toList();
        }
        if (pool.isEmpty()) {
            return null;
        }
        // 仅预览/选人时不推进轮询游标，避免打开发名片弹窗影响转人工分配顺序
        Long chosen = pickHandoffAgent(orgId, pool, false, false);
        return pool.stream().filter(user -> Objects.equals(user.getId(), chosen)).findFirst().orElse(pool.get(0));
    }

    private boolean cardCapable(SysUser user) {
        return user != null && (notBlank(user.getWecomUserId()) || notBlank(user.getWecomQrUrl()));
    }

    private Map<String, Object> cardStaffView(SysUser staff) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", staff.getId());
        view.put("name", safe(staff.getName()));
        view.put("role", safe(staff.getRole()));
        view.put("roleLabel", roleLabel(staff.getRole()));
        view.put("wecomUserIdConfigured", notBlank(staff.getWecomUserId()));
        view.put("qrConfigured", notBlank(staff.getWecomQrUrl()));
        return view;
    }

    private List<Map<String, Object>> cardStaffOptions(Long orgId) {
        List<SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .in(SysUser::getRole, AGENT_ROLES)
                .orderByAsc(SysUser::getId));
        return users.stream()
                .filter(user -> agentEligible(user, orgId) && cardCapable(user))
                .map(this::cardStaffView)
                .toList();
    }

    private String cardGuideText(WecomConfig config, SysUser staff) {
        String template = config != null && notBlank(config.getCardGuideText())
                ? config.getCardGuideText().trim() : DEFAULT_CARD_GUIDE_TEXT;
        String name = staff != null && notBlank(staff.getName()) ? staff.getName() : "课程顾问";
        return template.replace("{staffName}", name);
    }

    private Lead boundLead(Long orgId, String externalUserId) {
        return leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(Lead::getExternalUserId, externalUserId)
                .eq(Lead::getDeleted, 0)
                .orderByDesc(Lead::getId)
                .last("limit 1"));
    }

    private WecomMessage latestInbound(Long orgId, String externalUserId, String openKfId) {
        return messageMapper.selectOne(new LambdaQueryWrapper<WecomMessage>()
                .eq(WecomMessage::getOrgId, orgId)
                .eq(WecomMessage::getExternalUserId, externalUserId)
                .eq(WecomMessage::getDirection, "IN")
                .eq(notBlank(openKfId), WecomMessage::getOpenKfId, openKfId)
                .orderByDesc(WecomMessage::getSendTime)
                .orderByDesc(WecomMessage::getId)
                .last("limit 1"));
    }

    private LocalDateTime messageTime(WecomMessage message) {
        if (message == null) {
            return null;
        }
        return message.getSendTime() != null ? message.getSendTime() : message.getCreatedAt();
    }

    private int usedQuotaSince(Long orgId, String externalUserId, String openKfId, LocalDateTime since) {
        if (since == null) {
            return 0;
        }
        long used = messageMapper.selectCount(new LambdaQueryWrapper<WecomMessage>()
                .eq(WecomMessage::getOrgId, orgId)
                .eq(WecomMessage::getExternalUserId, externalUserId)
                .eq(WecomMessage::getDirection, "OUT")
                .eq(notBlank(openKfId), WecomMessage::getOpenKfId, openKfId)
                .ge(WecomMessage::getSendTime, since));
        return (int) used;
    }

    private LocalDateTime lastBusinessCardAt(Long orgId, String externalUserId) {
        WecomMessage message = messageMapper.selectOne(new LambdaQueryWrapper<WecomMessage>()
                .eq(WecomMessage::getOrgId, orgId)
                .eq(WecomMessage::getExternalUserId, externalUserId)
                .eq(WecomMessage::getDirection, "OUT")
                .eq(WecomMessage::getMsgType, "business_card")
                .orderByDesc(WecomMessage::getSendTime)
                .orderByDesc(WecomMessage::getId)
                .last("limit 1"));
        return message == null ? null : messageTime(message);
    }

    private WecomMessage sendCardGuideMessage(String token, Long orgId, String openKfId,
                                              String externalUserId, String content, boolean autoFlag) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("touser", externalUserId);
        body.put("open_kfid", openKfId);
        body.put("msgtype", "text");
        body.putObject("text").put("content", content);
        JsonNode data = callPostRetry(token, "/kf/send_msg", body);
        LocalDateTime now = LocalDateTime.now();
        WecomMessage message = new WecomMessage();
        message.setOrgId(orgId);
        message.setExternalUserId(externalUserId);
        message.setOpenKfId(openKfId);
        message.setDirection("OUT");
        message.setMsgType("text");
        message.setContent(content);
        String msgId = data.path("msgid").asText("");
        message.setMsgId(msgId.isBlank() ? "card-guide-" + UUID.randomUUID() : msgId);
        message.setAutoReply(autoFlag ? 1 : 0);
        message.setSendTime(now);
        message.setCreatedAt(now);
        messageMapper.insert(message);
        touchConversation(orgId, externalUserId, openKfId, content, now, false);
        return message;
    }

    private WecomMessage sendBusinessCardMessage(String token, Long orgId, WecomConversation conversation,
                                                 String openKfId, String externalUserId,
                                                 SysUser staff, boolean autoFlag) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("touser", externalUserId);
        body.put("open_kfid", openKfId);
        body.put("msgtype", "business_card");
        body.putObject("business_card").put("userid", safe(staff.getWecomUserId()).trim());
        JsonNode data = callPostRetry(token, "/kf/send_msg", body);
        LocalDateTime now = LocalDateTime.now();
        String content = "企业微信名片 · " + safe(staff.getName());
        WecomMessage message = new WecomMessage();
        message.setOrgId(orgId);
        message.setExternalUserId(externalUserId);
        message.setOpenKfId(openKfId);
        message.setDirection("OUT");
        message.setMsgType("business_card");
        message.setContent(content);
        String msgId = data.path("msgid").asText("");
        message.setMsgId(msgId.isBlank() ? "card-" + UUID.randomUUID() : msgId);
        message.setAutoReply(autoFlag ? 1 : 0);
        message.setSendTime(now);
        message.setCreatedAt(now);
        messageMapper.insert(message);
        touchConversation(orgId, externalUserId, openKfId, content, now, false);
        if (conversation != null && conversation.getId() != null) {
            conversationMapper.update(null, new LambdaUpdateWrapper<WecomConversation>()
                    .eq(WecomConversation::getId, conversation.getId())
                    .set(WecomConversation::getLastBusinessCardAt, now));
        }
        return message;
    }

    private record QrPayload(byte[] bytes, String ext) {
    }

    private WecomMessage sendCardQrMessage(String token, Long orgId, String openKfId,
                                           String externalUserId, SysUser staff, boolean autoFlag) {
        String qrUrl = safe(staff.getWecomQrUrl()).trim();
        if (qrUrl.isEmpty()) {
            throw new BizException("该员工未上传企业微信名片二维码");
        }
        QrPayload payload = loadQrPayload(orgId, qrUrl);
        String contentType = mediaContentType(payload.ext());
        if (!contentType.startsWith("image/")) {
            contentType = "image/png";
        }
        String mediaId = uploadMedia(token, "image", "business-card-qr." + payload.ext(),
                contentType, payload.bytes());
        ObjectNode body = objectMapper.createObjectNode();
        body.put("touser", externalUserId);
        body.put("open_kfid", openKfId);
        body.put("msgtype", "image");
        body.putObject("image").put("media_id", mediaId);
        JsonNode data = callPostRetry(token, "/kf/send_msg", body);
        LocalDateTime now = LocalDateTime.now();
        String content = "[企业微信二维码] " + safe(staff.getName());
        WecomMessage message = new WecomMessage();
        message.setOrgId(orgId);
        message.setExternalUserId(externalUserId);
        message.setOpenKfId(openKfId);
        message.setDirection("OUT");
        message.setMsgType("image");
        message.setContent(content);
        message.setMediaPath(qrUrl);
        message.setMediaId(mediaId);
        message.setFileName("企业微信二维码." + payload.ext());
        String msgId = data.path("msgid").asText("");
        message.setMsgId(msgId.isBlank() ? "card-qr-" + UUID.randomUUID() : msgId);
        message.setAutoReply(autoFlag ? 1 : 0);
        message.setSendTime(now);
        message.setCreatedAt(now);
        messageMapper.insert(message);
        touchConversation(orgId, externalUserId, openKfId, content, now, false);
        return message;
    }

    private QrPayload loadQrPayload(Long orgId, String qrUrl) {
        if (qrUrl.startsWith("/api/files/")) {
            LocalMedia local = readLocalMedia(orgId, qrUrl);
            if (local == null || local.bytes() == null || local.bytes().length == 0) {
                throw new BizException("员工二维码图片不存在或已失效，请重新上传");
            }
            return new QrPayload(local.bytes(), local.ext());
        }
        if (qrUrl.startsWith("http://") || qrUrl.startsWith("https://")) {
            try {
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(qrUrl))
                        .timeout(Duration.ofSeconds(20))
                        .GET()
                        .build();
                HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
                if (response.statusCode() >= 400) {
                    throw new BizException("下载员工二维码失败：HTTP " + response.statusCode());
                }
                byte[] bytes = response.body();
                if (bytes == null || bytes.length == 0) {
                    throw new BizException("员工二维码图片为空");
                }
                if (bytes.length > 5L * 1024 * 1024) {
                    throw new BizException("员工二维码图片不能超过 5MB");
                }
                String contentType = response.headers().firstValue("Content-Type").orElse("").toLowerCase();
                String ext;
                if (contentType.contains("jpeg") || contentType.contains("jpg")) {
                    ext = "jpg";
                } else if (contentType.contains("webp")) {
                    ext = "webp";
                } else if (contentType.contains("gif")) {
                    ext = "gif";
                } else if (contentType.contains("png")) {
                    ext = "png";
                } else {
                    String path = URI.create(qrUrl).getPath();
                    ext = path != null && path.contains(".")
                            ? path.substring(path.lastIndexOf('.') + 1).toLowerCase() : "png";
                }
                if (!List.of("png", "jpg", "jpeg", "webp", "gif").contains(ext)) {
                    ext = "png";
                }
                return new QrPayload(bytes, ext);
            } catch (BizException e) {
                throw e;
            } catch (Exception e) {
                throw new BizException("下载员工二维码失败：" + e.getMessage());
            }
        }
        throw new BizException("员工二维码地址格式不正确，请重新上传或填写图片地址");
    }

    @Transactional
    public Map<String, Object> saveConfig(Long orgId, Map<String, Object> body) {
        WecomConfig config = configMapper.selectOne(new LambdaQueryWrapper<WecomConfig>()
                .eq(WecomConfig::getOrgId, orgId).last("limit 1"));
        boolean isNew = config == null;
        if (isNew) {
            config = new WecomConfig();
            config.setOrgId(orgId);
            config.setEnabled(1);
        }
        boolean wasProviderManaged = providerManaged(config);
        // 微信客服版本：默认联合版；切换版本时下面会清空 token 缓存，避免串用旧凭据换到的 token
        String mode = Objects.toString(body.get("mode"), "").trim().toUpperCase();
        if (!mode.isEmpty()) {
            if (!MODE_WECOM.equals(mode) && !MODE_STANDALONE.equals(mode)) {
                throw new BizException("微信客服版本只支持联合版（WECOM）或独立版（STANDALONE）");
            }
            config.setMode(mode);
        } else if (!notBlank(config.getMode())) {
            config.setMode(MODE_WECOM);
        }
        // 平台转人工自动分配策略：轮询 / 当前人工接待中会话数最少
        String handoffStrategy = Objects.toString(body.get("handoffStrategy"), "").trim().toUpperCase();
        if (!handoffStrategy.isEmpty()) {
            if (!STRATEGY_ROUND_ROBIN.equals(handoffStrategy)
                    && !STRATEGY_LEAST_ACTIVE.equals(handoffStrategy)) {
                throw new BizException("自动分配策略只支持轮询（ROUND_ROBIN）或最少接待中（LEAST_ACTIVE）");
            }
            config.setHandoffStrategy(handoffStrategy);
        } else if (!notBlank(config.getHandoffStrategy())) {
            config.setHandoffStrategy(STRATEGY_LEAST_ACTIVE);
        }
        // 联合版转接提示语：trans 返回 msg_code 时给家长发一条提示，默认开启
        if (body.get("handoffPrompt") != null) {
            config.setHandoffPrompt(flag(body.get("handoffPrompt")) ? 1 : 0);
        } else if (config.getHandoffPrompt() == null) {
            config.setHandoffPrompt(1);
        }
        // 独立版企业微信名片：转人工后自动发名片（默认关）、引导语、二维码兜底（默认开）
        if (body.get("cardOnHandoff") != null) {
            config.setCardOnHandoff(Boolean.parseBoolean(String.valueOf(body.get("cardOnHandoff"))) ? 1 : 0);
        } else if (config.getCardOnHandoff() == null) {
            config.setCardOnHandoff(0);
        }
        if (body.get("cardQrFallback") != null) {
            config.setCardQrFallback(Boolean.parseBoolean(String.valueOf(body.get("cardQrFallback"))) ? 1 : 0);
        } else if (config.getCardQrFallback() == null) {
            config.setCardQrFallback(1);
        }
        if (body.get("cardGuideText") != null) {
            String guideText = Objects.toString(body.get("cardGuideText"), "").trim();
            if (guideText.length() > 500) {
                throw new BizException("名片引导语最多 500 个字符");
            }
            config.setCardGuideText(guideText);
        }
        String corpId = Objects.toString(body.get("corpId"), "").trim();
        if (!corpId.isEmpty()) {
            config.setCorpId(corpId);
        }
        String secret = Objects.toString(body.get("secret"), "").trim();
        if (!secret.isEmpty() && !secret.contains("****")) {
            // 按当前保存的版本写入对应 Secret，避免联合版与独立版互相覆盖
            if (MODE_STANDALONE.equals(config.getMode())) {
                config.setStandaloneSecret(secret);
            } else {
                config.setSecret(secret);
            }
        }
        String openKfId = Objects.toString(body.get("openKfId"), "").trim();
        if (!openKfId.isEmpty()) {
            if (wasProviderManaged) {
                if (!Objects.equals(openKfId, safe(config.getOpenKfId()))) {
                    log.info("wecom provider managed org={} ignores manual openKfId change, synced value={}",
                            orgId, config.getOpenKfId());
                }
            } else {
                config.setOpenKfId(openKfId);
            }
        }
        String appSecret = Objects.toString(body.get("appSecret"), "").trim();
        if (!appSecret.isEmpty() && !appSecret.contains("****")) {
            config.setAppSecret(appSecret);
        }
        String callbackToken = Objects.toString(body.get("token"), "").trim();
        if (!callbackToken.isEmpty()) {
            config.setToken(callbackToken);
        }
        String aesKey = Objects.toString(body.get("encodingAesKey"), "").trim();
        if (!aesKey.isEmpty() && !aesKey.contains("****")) {
            config.setEncodingAesKey(aesKey);
        }
        String agentId = Objects.toString(body.get("agentId"), "").trim();
        if (!agentId.isEmpty()) {
            config.setAgentId(agentId);
        }
        // 回调 URL：允许自定义（独立域名 / 反向代理 / 内网穿透），留空保存则恢复系统默认地址
        if (body.containsKey("callbackUrl")) {
            String customCallback = Objects.toString(body.get("callbackUrl"), "").trim();
            if (!customCallback.isEmpty()) {
                if (customCallback.length() > 300) {
                    throw new BizException("回调 URL 最多 300 个字符");
                }
                if (!customCallback.matches("^https?://[^\\s]+$")) {
                    throw new BizException("回调 URL 必须是 http:// 或 https:// 开头的完整地址");
                }
                config.setCallbackUrl(customCallback);
            } else {
                // 用空串而不是 null，确保 MyBatis-Plus updateById 能把已保存的自定义地址清掉
                config.setCallbackUrl("");
            }
        }
        if (body.get("autoReply") != null) {
            config.setAutoReply(Boolean.parseBoolean(String.valueOf(body.get("autoReply"))) ? 1 : 0);
        } else if (config.getAutoReply() == null) {
            config.setAutoReply(1);
        }
        if (body.get("autoReplyPrompt") != null) {
            config.setAutoReplyPrompt(Objects.toString(body.get("autoReplyPrompt")));
        }
        if (body.get("autoReplyMax") != null) {
            config.setAutoReplyMax(Integer.valueOf(String.valueOf(body.get("autoReplyMax"))));
        } else if (config.getAutoReplyMax() == null) {
            config.setAutoReplyMax(15);
        }
        if (body.get("autoReplyFreshMinutes") != null) {
            int fresh = 10;
            try {
                fresh = Integer.parseInt(String.valueOf(body.get("autoReplyFreshMinutes")).trim());
            } catch (NumberFormatException ignored) {
                // 非法值回落默认 10 分钟
            }
            config.setAutoReplyFreshMinutes(Math.max(1, Math.min(1440, fresh)));
        } else if (config.getAutoReplyFreshMinutes() == null) {
            config.setAutoReplyFreshMinutes(10);
        }
        // 服务商代管强制独立版 + 默认客服账号以服务商同步结果为准，不允许在对接配置里手工修改
        if (wasProviderManaged) {
            String requestedMode = Objects.toString(body.get("mode"), "").trim().toUpperCase();
            if (!requestedMode.isEmpty() && !MODE_STANDALONE.equals(requestedMode)) {
                throw new BizException("服务商代管模式只能使用独立版，不能切换为联合版");
            }
            config.setMode(MODE_STANDALONE);
        }
        if (body.get("humanDelay") != null) {
            config.setHumanDelay(Boolean.parseBoolean(String.valueOf(body.get("humanDelay"))) ? 1 : 0);
        } else if (config.getHumanDelay() == null) {
            config.setHumanDelay(1);
        }
        if (body.get("aiSuggest") != null) {
            config.setAiSuggest(Boolean.parseBoolean(String.valueOf(body.get("aiSuggest"))) ? 1 : 0);
        } else if (config.getAiSuggest() == null) {
            config.setAiSuggest(1);
        }
        if (body.get("welcomeMessage") != null) {
            config.setWelcomeMessage(sanitizeWelcomeMessage(Objects.toString(body.get("welcomeMessage"))));
        }
        if (isNew) {
            configMapper.insert(config);
        } else {
            configMapper.updateById(config);
        }
        // 配置或版本变更后清掉该机构全部 token 缓存（key 以 orgId: 开头）
        tokenCache.keySet().removeIf(key -> key.startsWith(orgId + ":"));
        invalidateServicerCacheOrg(orgId);
        return configView(orgId, "");
    }

    public Map<String, Object> test(Long orgId) {
        WecomConfig config = requireConfig(orgId);
        String token = accessToken(config);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tokenOk", true);
        CachedToken cached = tokenCache.get(tokenCacheKey(config, effectiveSecret(config), "kf"));
        result.put("expiresIn", cached == null ? 7200
                : Math.max(0, (cached.expireAt() - System.currentTimeMillis()) / 1000));

        JsonNode accounts = callPost(token, "/kf/account/list", objectMapper.createObjectNode()
                .put("offset", 0).put("limit", 100));
        List<String> kfIds = new ArrayList<>();
        accounts.path("account_list").forEach(node -> kfIds.add(node.path("open_kfid").asText()));
        result.put("kfAccounts", kfIds);
        result.put("kfIdOk", notBlank(config.getOpenKfId()) && kfIds.contains(config.getOpenKfId()));
        return result;
    }

    private List<Map<String, Object>> conversationsLegacy(Long orgId) {
        WecomConfig config = config(orgId);
        boolean canRefreshNickname = config != null
                && (providerManaged(config) ? providerTokenService.hasActiveAuth(orgId)
                : (notBlank(config.getCorpId()) && notBlank(effectiveSecret(config))));
        if (canRefreshNickname) {
            try {
                fillNicknames(config, accessToken(config), orgId);
            } catch (Exception e) {
                log.debug("nickname refresh skipped: {}", e.getMessage());
            }
        }
        // 招生顾问只看自己负责的客户（以及未分配的新客户），校长 / 平台管理员看全部
        Set<String> visible = scopeService.visibleWecomExternalUserIds();
        // 每个客服账号各自保留一条会话：同一家长分别咨询 cece / ceshi1 / ceshi2 时，
        // 各客服的会话与消息互不合并，前端按 openKfId 筛选、进入对应会话只加载该客服的消息
        List<WecomConversation> list = conversationMapper.selectList(new LambdaQueryWrapper<WecomConversation>()
                        .eq(WecomConversation::getOrgId, orgId)
                        .isNotNull(WecomConversation::getExternalUserId)
                        .ne(WecomConversation::getExternalUserId, "")
                        .orderByDesc(WecomConversation::getLastMessageTime)
                        .orderByDesc(WecomConversation::getId)
                        .last("limit 100")).stream()
                .filter(conversation -> visible == null || visible.contains(conversation.getExternalUserId()))
                .toList();
        // 独立版或联合版平台内转人工（无接待人员兜底）：会话列表带出当前接待状态与坐席姓名；
        // 联合版由企微接待人员接待的会话（handoff_servicer_userid 有值）不展示平台接待操作
        boolean standaloneMode = standalone(config);
        String configMode = mode(config);
        Set<Long> agentIds = list.stream().map(WecomConversation::getAssignedAgentId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> agentNames = new HashMap<>();
        if (!agentIds.isEmpty()) {
            userMapper.selectBatchIds(agentIds)
                    .forEach(user -> agentNames.put(user.getId(), safe(user.getName())));
        }
        // 会话对应的线索客户，前端据此展示「已关联 / 未关联」并支持跳转
        Map<String, Lead> boundLeads = leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                        .eq(Lead::getOrgId, orgId)
                        .eq(Lead::getDeleted, 0)
                        .isNotNull(Lead::getExternalUserId)
                        .ne(Lead::getExternalUserId, "")).stream()
                .collect(Collectors.toMap(Lead::getExternalUserId, l -> l, (a, b) -> a));
        // 会话对应的学员家长：家长绑定后可直接推送提醒
        Set<String> externalIds = list.stream().map(WecomConversation::getExternalUserId)
                .filter(id -> id != null && !id.isBlank()).collect(Collectors.toSet());
        Map<String, com.qiming.ai.entity.Student> boundStudents = externalIds.isEmpty() ? Map.of()
                : studentMapper.selectList(new LambdaQueryWrapper<com.qiming.ai.entity.Student>()
                        .eq(com.qiming.ai.entity.Student::getOrgId, orgId)
                        .in(com.qiming.ai.entity.Student::getWecomExternalUserId, externalIds))
                .stream().collect(Collectors.toMap(com.qiming.ai.entity.Student::getWecomExternalUserId,
                        s -> s, (a, b) -> a));
        // 未读按当前登录人的已读水位实时算：同一客户多条客服会话共用一条个人水位
        // 负责人变更时基线可能没写成功，首次打开列表按「最后一条我方 OUT」兜底补齐，已有水位的客户不受影响
        readService.ensureBaseline(orgId, UserContext.userId(), externalIds);
        Map<String, Integer> unread = readService.unreadByConversation(orgId, UserContext.userId(), externalIds);
        return list.stream().map(c -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", c.getId());
            view.put("externalUserId", c.getExternalUserId());
            view.put("openKfId", c.getOpenKfId());
            view.put("kfName", notBlank(c.getOpenKfId()) ? kfName(orgId, c.getOpenKfId()) : "未知客服");
            view.put("nickname", notBlank(c.getNickname()) ? c.getNickname() : "微信客户 " + tail(c.getExternalUserId()));
            view.put("lastMessage", c.getLastMessage());
            view.put("lastMessageTime", c.getLastMessageTime());
            view.put("unread", unread.getOrDefault(
                    WecomReadService.conversationKey(c.getExternalUserId(), c.getOpenKfId()), 0));
            view.put("replyStatus", c.getReplyStatus());
            view.put("mode", configMode);
            view.put("platformHandoff", standaloneMode || isPlatformManagedHandoff(c));
            view.put("handoffStatus", currentHandoff(c));
            view.put("handoffServicerUserId", safe(c.getHandoffServicerUserId()));
            view.put("assignedAgentId", c.getAssignedAgentId());
            view.put("assignedAgentName", c.getAssignedAgentId() == null
                    ? "" : agentNames.getOrDefault(c.getAssignedAgentId(), ""));
            view.put("handoffAt", c.getHandoffAt());
            view.put("claimedAt", c.getClaimedAt());
            view.put("handoffNote", safe(c.getHandoffNote()));
            view.put("aiStage", safe(c.getAiStage()));
            view.put("aiTags", safe(c.getAiTags()));
            view.put("aiSummary", safe(c.getAiSummary()));
            view.put("aiNextAction", safe(c.getAiNextAction()));
            view.put("aiMemoryAt", c.getAiMemoryAt());
            Lead lead = boundLeads.get(c.getExternalUserId());
            view.put("leadId", lead == null ? null : lead.getId());
            view.put("leadName", lead == null ? "" : (notBlank(lead.getChildName()) ? lead.getChildName() : "未命名线索"));
            com.qiming.ai.entity.Student student = boundStudents.get(c.getExternalUserId());
            view.put("studentId", student == null ? null : student.getId());
            view.put("studentName", student == null ? "" : student.getName());
            return view;
        }).toList();
    }

    /** 当前机构生效的企业主体 CorpID：服务商代管优先取授权企业，其次自营配置 */
    public String currentCorpId(Long orgId) {
        WecomConfig config = config(orgId);
        if (config == null) {
            return "";
        }
        if (providerManaged(config)) {
            com.qiming.ai.entity.WecomProviderAuth auth = providerTokenService.activeAuthByOrg(orgId);
            if (auth != null && notBlank(auth.getAuthorizedCorpId())) {
                return auth.getAuthorizedCorpId().trim();
            }
        }
        return safe(config.getCorpId()).trim();
    }

    public String currentAccessMode(Long orgId) {
        WecomConfig config = config(orgId);
        return config == null ? ACCESS_SELF : accessMode(config);
    }

    /** 登录用：机构当前企微主体 CorpID */
    public String loginCorpId(Long orgId) {
        return currentCorpId(orgId);
    }

    /** 登录用：自建应用 AgentId */
    public String loginAgentId(Long orgId) {
        WecomConfig config = config(orgId);
        return config == null ? "" : safe(config.getAgentId()).trim();
    }

    /** 登录用：换取 OAuth code 对应的企微 access_token（优先自建应用 Secret，服务商模式用被授权企业 token） */
    public String loginAccessToken(Long orgId) {
        WecomConfig config = config(orgId);
        if (config == null) {
            throw new BizException("企业微信尚未接入，请先在「企业微信接入」完成配置");
        }
        return appToken(config);
    }

    /** 更换企业主体时：停用旧主体客服账号并清空同步游标，保留 AI 配置与历史会话 */
    public void archiveOldSubjectKf(Long orgId) {
        kfMapper.update(null, new LambdaUpdateWrapper<WecomKf>()
                .eq(WecomKf::getOrgId, orgId)
                .set(WecomKf::getDisabled, 1)
                .set(WecomKf::getSyncCursor, null));
    }

    private String conversationStateKey(String corpId, String externalUserId, String openKfId) {
        return safe(corpId) + "|" + safe(externalUserId) + "|" + safe(openKfId);
    }

    public List<Map<String, Object>> conversations(Long orgId) {
        return conversations(orgId, "current");
    }

    /**
     * 会话列表：按企业主体隔离。scope=current 当前主体，history 历史主体只读，deleted 当前主体下当前登录人删除的会话。
     */
    public List<Map<String, Object>> conversations(Long orgId, String scope) {
        WecomConfig config = config(orgId);
        boolean canRefreshNickname = config != null
                && (providerManaged(config) ? providerTokenService.hasActiveAuth(orgId)
                : (notBlank(config.getCorpId()) && notBlank(effectiveSecret(config))));
        if (canRefreshNickname) {
            try {
                fillNicknames(config, accessToken(config), orgId);
            } catch (Exception e) {
                log.debug("nickname refresh skipped: {}", e.getMessage());
            }
        }
        String currentCorp = currentCorpId(orgId);
        String normalizedScope = safe(scope).trim().toLowerCase(Locale.ROOT);
        boolean historyScope = "history".equals(normalizedScope);
        boolean deletedScope = "deleted".equals(normalizedScope);
        Long userId = UserContext.userId();
        Map<String, com.qiming.ai.entity.WecomConversationUserState> states = new LinkedHashMap<>();
        if (userId != null) {
            for (com.qiming.ai.entity.WecomConversationUserState st : conversationStateMapper.selectList(
                    new LambdaQueryWrapper<com.qiming.ai.entity.WecomConversationUserState>()
                            .eq(com.qiming.ai.entity.WecomConversationUserState::getOrgId, orgId)
                            .eq(com.qiming.ai.entity.WecomConversationUserState::getUserId, userId))) {
                states.put(conversationStateKey(st.getCorpId(), st.getExternalUserId(), st.getOpenKfId()), st);
            }
        }
        Set<String> visible = scopeService.visibleWecomExternalUserIds();
        LambdaQueryWrapper<WecomConversation> query = new LambdaQueryWrapper<WecomConversation>()
                .eq(WecomConversation::getOrgId, orgId)
                .isNotNull(WecomConversation::getExternalUserId)
                .ne(WecomConversation::getExternalUserId, "");
        if (historyScope) {
            if (notBlank(currentCorp)) {
                query.and(w -> w.ne(WecomConversation::getCorpId, currentCorp)
                        .or().isNull(WecomConversation::getCorpId)
                        .or().eq(WecomConversation::getCorpId, SUBJECT_LEGACY));
            }
        } else {
            query.eq(WecomConversation::getCorpId, currentCorp);
        }
        query.orderByDesc(WecomConversation::getLastMessageTime)
                .orderByDesc(WecomConversation::getId)
                .last("limit 200");
        List<WecomConversation> raw = conversationMapper.selectList(query).stream()
                .filter(conversation -> visible == null || visible.contains(conversation.getExternalUserId()))
                .toList();
        List<WecomConversation> list = new ArrayList<>();
        for (WecomConversation c : raw) {
            com.qiming.ai.entity.WecomConversationUserState st = states.get(
                    conversationStateKey(c.getCorpId(), c.getExternalUserId(), c.getOpenKfId()));
            boolean hidden = st != null && st.getHiddenAt() != null;
            if (deletedScope) {
                if (!historyScope && hidden) {
                    list.add(c);
                }
            } else if (historyScope) {
                list.add(c);
            } else if (!hidden) {
                list.add(c);
            }
        }
        if (!historyScope && !deletedScope) {
            list.sort((a, b) -> {
                com.qiming.ai.entity.WecomConversationUserState sa = states.get(
                        conversationStateKey(a.getCorpId(), a.getExternalUserId(), a.getOpenKfId()));
                com.qiming.ai.entity.WecomConversationUserState sb = states.get(
                        conversationStateKey(b.getCorpId(), b.getExternalUserId(), b.getOpenKfId()));
                boolean pa = sa != null && nvl(sa.getPinned()) == 1;
                boolean pb = sb != null && nvl(sb.getPinned()) == 1;
                if (pa != pb) {
                    return pa ? -1 : 1;
                }
                if (pa) {
                    LocalDateTime ta = sa.getPinnedAt() == null ? LocalDateTime.MIN : sa.getPinnedAt();
                    LocalDateTime tb = sb.getPinnedAt() == null ? LocalDateTime.MIN : sb.getPinnedAt();
                    int cmp = tb.compareTo(ta);
                    if (cmp != 0) {
                        return cmp;
                    }
                }
                LocalDateTime la = a.getLastMessageTime() == null ? LocalDateTime.MIN : a.getLastMessageTime();
                LocalDateTime lb = b.getLastMessageTime() == null ? LocalDateTime.MIN : b.getLastMessageTime();
                int cmp = lb.compareTo(la);
                if (cmp != 0) {
                    return cmp;
                }
                long ia = a.getId() == null ? 0L : a.getId();
                long ib = b.getId() == null ? 0L : b.getId();
                return Long.compare(ib, ia);
            });
        }
        boolean standaloneMode = standalone(config);
        String configMode = mode(config);
        Set<Long> agentIds = list.stream().map(WecomConversation::getAssignedAgentId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> agentNames = new HashMap<>();
        if (!agentIds.isEmpty()) {
            userMapper.selectBatchIds(agentIds)
                    .forEach(user -> agentNames.put(user.getId(), safe(user.getName())));
        }
        Map<String, Lead> boundLeads = leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                        .eq(Lead::getOrgId, orgId)
                        .eq(Lead::getDeleted, 0)
                        .isNotNull(Lead::getExternalUserId)
                        .ne(Lead::getExternalUserId, "")).stream()
                .collect(Collectors.toMap(Lead::getExternalUserId, l -> l, (a, b) -> a));
        Set<String> externalIds = list.stream().map(WecomConversation::getExternalUserId)
                .filter(id -> id != null && !id.isBlank()).collect(Collectors.toSet());
        Map<String, com.qiming.ai.entity.Student> boundStudents = externalIds.isEmpty() ? Map.of()
                : studentMapper.selectList(new LambdaQueryWrapper<com.qiming.ai.entity.Student>()
                        .eq(com.qiming.ai.entity.Student::getOrgId, orgId)
                        .in(com.qiming.ai.entity.Student::getWecomExternalUserId, externalIds))
                .stream().collect(Collectors.toMap(com.qiming.ai.entity.Student::getWecomExternalUserId,
                        s -> s, (a, b) -> a));
        readService.ensureBaseline(orgId, userId, externalIds);
        Map<String, Integer> unread = readService.unreadByConversation(orgId, userId, externalIds);
        Map<String, LocalDateTime> lastInbound = lastInboundTimes(orgId, externalIds);
        LocalDateTime now = LocalDateTime.now();
        return list.stream().map(c -> {
            boolean isHistory = historyScope || !Objects.equals(safe(c.getCorpId()), safe(currentCorp))
                    || SUBJECT_LEGACY.equalsIgnoreCase(safe(c.getCorpId()));
            com.qiming.ai.entity.WecomConversationUserState st = states.get(
                    conversationStateKey(c.getCorpId(), c.getExternalUserId(), c.getOpenKfId()));
            String inboundKey = WecomReadService.conversationKey(c.getExternalUserId(), c.getOpenKfId());
            LocalDateTime lastIn = lastInbound.get(inboundKey);
            LocalDateTime replyDeadline = lastIn == null ? null : lastIn.plusHours(48);
            boolean canReply = !isHistory && replyDeadline != null && replyDeadline.isAfter(now);
            int unreadCount = isHistory ? 0 : unread.getOrDefault(inboundKey, 0);
            if (!isHistory && st != null && nvl(st.getMarkedUnread()) == 1) {
                unreadCount = Math.max(unreadCount, 1);
            }
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", c.getId());
            view.put("externalUserId", c.getExternalUserId());
            view.put("openKfId", c.getOpenKfId());
            view.put("kfName", notBlank(c.getOpenKfId()) ? kfName(orgId, c.getOpenKfId()) : "未知客服");
            view.put("nickname", notBlank(c.getNickname()) ? c.getNickname() : "微信客户 " + tail(c.getExternalUserId()));
            view.put("lastMessage", c.getLastMessage());
            view.put("lastMessageTime", c.getLastMessageTime());
            view.put("unread", unreadCount);
            view.put("replyStatus", c.getReplyStatus());
            view.put("mode", configMode);
            view.put("corpId", safe(c.getCorpId()));
            view.put("accessMode", safe(c.getAccessMode()));
            view.put("history", isHistory);
            view.put("pinned", st != null && nvl(st.getPinned()) == 1);
            view.put("pinnedAt", st == null ? null : st.getPinnedAt());
            view.put("muted", st != null && nvl(st.getMuted()) == 1);
            view.put("important", st != null && nvl(st.getImportant()) == 1);
            view.put("markedUnread", st != null && nvl(st.getMarkedUnread()) == 1);
            view.put("hidden", st != null && st.getHiddenAt() != null);
            view.put("hiddenAt", st == null ? null : st.getHiddenAt());
            view.put("remark", st == null ? "" : safe(st.getRemark()));
            view.put("canReply", canReply);
            view.put("replyDeadline", replyDeadline);
            view.put("lastInboundAt", lastIn);
            view.put("platformHandoff", !isHistory && (standaloneMode || isPlatformManagedHandoff(c)));
            view.put("handoffStatus", currentHandoff(c));
            view.put("handoffServicerUserId", safe(c.getHandoffServicerUserId()));
            view.put("assignedAgentId", c.getAssignedAgentId());
            view.put("assignedAgentName", c.getAssignedAgentId() == null
                    ? "" : agentNames.getOrDefault(c.getAssignedAgentId(), ""));
            view.put("handoffAt", c.getHandoffAt());
            view.put("claimedAt", c.getClaimedAt());
            view.put("handoffNote", safe(c.getHandoffNote()));
            view.put("aiStage", safe(c.getAiStage()));
            view.put("aiTags", safe(c.getAiTags()));
            view.put("aiSummary", safe(c.getAiSummary()));
            view.put("aiNextAction", safe(c.getAiNextAction()));
            view.put("aiMemoryAt", c.getAiMemoryAt());
            Lead lead = boundLeads.get(c.getExternalUserId());
            view.put("leadId", lead == null ? null : lead.getId());
            view.put("leadName", lead == null ? "" : (notBlank(lead.getChildName()) ? lead.getChildName() : "未命名线索"));
            com.qiming.ai.entity.Student student = boundStudents.get(c.getExternalUserId());
            view.put("studentId", student == null ? null : student.getId());
            view.put("studentName", student == null ? "" : safe(student.getName()));
            return view;
        }).toList();
    }

    private Map<String, LocalDateTime> lastInboundTimes(Long orgId, Collection<String> externalIds) {
        Map<String, LocalDateTime> result = new LinkedHashMap<>();
        if (externalIds == null || externalIds.isEmpty()) {
            return result;
        }
        try {
            com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<WecomMessage> query =
                    new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<>();
            query.select("external_user_id", "open_kf_id", "MAX(COALESCE(send_time, created_at)) AS last_time")
                    .eq("org_id", orgId)
                    .eq("direction", "IN")
                    .in("external_user_id", externalIds)
                    .groupBy("external_user_id", "open_kf_id");
            for (Map<String, Object> row : messageMapper.selectMaps(query)) {
                String key = WecomReadService.conversationKey(mapText(row, "external_user_id"), mapText(row, "open_kf_id"));
                LocalDateTime time = toDateTime(mapValue(row, "last_time"));
                if (time != null) {
                    result.put(key, time);
                }
            }
        } catch (Exception e) {
            log.debug("last inbound times skipped: {}", e.getMessage());
        }
        return result;
    }

    private Object mapValue(Map<String, Object> row, String key) {
        if (row == null) {
            return null;
        }
        if (row.containsKey(key)) {
            return row.get(key);
        }
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(key)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private String mapText(Map<String, Object> row, String key) {
        Object value = mapValue(row, key);
        return value == null ? "" : String.valueOf(value);
    }

    private LocalDateTime toDateTime(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LocalDateTime ldt) {
            return ldt;
        }
        if (value instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime();
        }
        if (value instanceof java.util.Date date) {
            return new java.sql.Timestamp(date.getTime()).toLocalDateTime();
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return LocalDateTime.parse(text.replace(' ', 'T'));
        } catch (Exception e) {
            return null;
        }
    }

    public List<WecomMessage> messages(Long orgId, String externalUserId, String openKfId) {
        return messages(orgId, externalUserId, openKfId, null, null);
    }

    public List<WecomMessage> messages(Long orgId, String externalUserId, String openKfId, Long beforeId) {
        return messages(orgId, externalUserId, openKfId, beforeId, null);
    }

    /**
     * 会话消息：默认返回最新的 200 条并按时间正序，长会话打开就能看到最新一条；
     * 需要往前翻历史时把当前最早一条的 id 作为 beforeId 再取一页。
     * 同一客户可能咨询多个客服账号，这里必须按 openKfId 隔离，避免 cece / ceshi1 / ceshi2 的消息串在一起。
     */
    public List<WecomMessage> messages(Long orgId, String externalUserId, String openKfId, Long beforeId, String corpId) {
        LambdaQueryWrapper<WecomMessage> query = new LambdaQueryWrapper<WecomMessage>()
                .eq(WecomMessage::getOrgId, orgId)
                .eq(WecomMessage::getExternalUserId, externalUserId);
        if (notBlank(openKfId)) {
            query.eq(WecomMessage::getOpenKfId, openKfId);
        }
        if (notBlank(corpId)) {
            query.eq(WecomMessage::getCorpId, corpId.trim());
        }
        if (beforeId != null && beforeId > 0) {
            query.lt(WecomMessage::getId, beforeId);
        }
        List<WecomMessage> list = messageMapper.selectList(
                query.orderByDesc(WecomMessage::getId).last("limit 200"));
        Collections.reverse(list);
        return list;
    }

    /** 会话个人状态：置顶 / 免打扰 / 重要 / 标记未读 / 软删除 / 备注 */
    public Map<String, Object> updateConversationState(Long orgId, Long userId, Map<String, Object> body) {
        if (userId == null) {
            throw new BizException(401, "请先登录");
        }
        Map<String, Object> payload = body == null ? Map.of() : body;
        String externalUserId = Objects.toString(payload.get("externalUserId"), "").trim();
        String openKfId = Objects.toString(payload.get("openKfId"), "").trim();
        if (!notBlank(externalUserId)) {
            throw new BizException("缺少会话客户");
        }
        WecomConversation conv = findConversation(orgId, externalUserId, openKfId);
        if (conv == null) {
            throw new BizException("会话不存在");
        }
        String corpId = notBlank(conv.getCorpId()) ? conv.getCorpId() : currentCorpId(orgId);
        WecomConversationUserState st = conversationStateMapper.selectOne(
                new LambdaQueryWrapper<WecomConversationUserState>()
                        .eq(WecomConversationUserState::getOrgId, orgId)
                        .eq(WecomConversationUserState::getUserId, userId)
                        .eq(WecomConversationUserState::getCorpId, corpId)
                        .eq(WecomConversationUserState::getExternalUserId, externalUserId)
                        .eq(WecomConversationUserState::getOpenKfId, openKfId)
                        .last("limit 1"));
        LocalDateTime now = LocalDateTime.now();
        boolean isNew = st == null;
        if (isNew) {
            st = new WecomConversationUserState();
            st.setOrgId(orgId);
            st.setUserId(userId);
            st.setCorpId(corpId);
            st.setExternalUserId(externalUserId);
            st.setOpenKfId(openKfId);
            st.setPinned(0);
            st.setMuted(0);
            st.setImportant(0);
            st.setMarkedUnread(0);
            st.setCreatedAt(now);
        }
        if (payload.containsKey("pinned")) {
            boolean value = boolValue(payload.get("pinned"));
            st.setPinned(value ? 1 : 0);
            st.setPinnedAt(value ? now : null);
        }
        if (payload.containsKey("muted")) {
            st.setMuted(boolValue(payload.get("muted")) ? 1 : 0);
        }
        if (payload.containsKey("important")) {
            st.setImportant(boolValue(payload.get("important")) ? 1 : 0);
        }
        if (payload.containsKey("markedUnread")) {
            st.setMarkedUnread(boolValue(payload.get("markedUnread")) ? 1 : 0);
        }
        if (payload.containsKey("hidden")) {
            boolean hidden = boolValue(payload.get("hidden"));
            st.setHiddenAt(hidden ? now : null);
        }
        if (payload.containsKey("remark")) {
            String remark = Objects.toString(payload.get("remark"), "").trim();
            if (remark.length() > 200) {
                remark = remark.substring(0, 200);
            }
            st.setRemark(remark);
        }
        st.setUpdatedAt(now);
        if (isNew) {
            conversationStateMapper.insert(st);
        } else {
            // updateById 默认忽略 null 字段，会导致恢复会话（hiddenAt=null）/取消置顶（pinnedAt=null）/清空备注不落库
            conversationStateMapper.update(null, new LambdaUpdateWrapper<WecomConversationUserState>()
                    .eq(WecomConversationUserState::getId, st.getId())
                    .set(WecomConversationUserState::getPinned, st.getPinned())
                    .set(WecomConversationUserState::getPinnedAt, st.getPinnedAt())
                    .set(WecomConversationUserState::getMuted, st.getMuted())
                    .set(WecomConversationUserState::getImportant, st.getImportant())
                    .set(WecomConversationUserState::getMarkedUnread, st.getMarkedUnread())
                    .set(WecomConversationUserState::getHiddenAt, st.getHiddenAt())
                    .set(WecomConversationUserState::getRemark, st.getRemark())
                    .set(WecomConversationUserState::getUpdatedAt, st.getUpdatedAt()));
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("externalUserId", externalUserId);
        view.put("openKfId", openKfId);
        view.put("corpId", corpId);
        view.put("pinned", nvl(st.getPinned()) == 1);
        view.put("muted", nvl(st.getMuted()) == 1);
        view.put("important", nvl(st.getImportant()) == 1);
        view.put("markedUnread", nvl(st.getMarkedUnread()) == 1);
        view.put("hidden", st.getHiddenAt() != null);
        view.put("remark", safe(st.getRemark()));
        return view;
    }

    public void clearMarkedUnread(Long orgId, Long userId, String externalUserId, String openKfId) {
        if (userId == null || !notBlank(externalUserId)) {
            return;
        }
        LambdaUpdateWrapper<WecomConversationUserState> update = new LambdaUpdateWrapper<WecomConversationUserState>()
                .eq(WecomConversationUserState::getOrgId, orgId)
                .eq(WecomConversationUserState::getUserId, userId)
                .eq(WecomConversationUserState::getExternalUserId, externalUserId)
                .set(WecomConversationUserState::getMarkedUnread, 0)
                .set(WecomConversationUserState::getUpdatedAt, LocalDateTime.now());
        if (notBlank(openKfId)) {
            update.eq(WecomConversationUserState::getOpenKfId, openKfId);
        }
        conversationStateMapper.update(null, update);
    }

    public void clearAllMarkedUnread(Long orgId, Long userId) {
        if (userId == null) {
            return;
        }
        conversationStateMapper.update(null, new LambdaUpdateWrapper<WecomConversationUserState>()
                .eq(WecomConversationUserState::getOrgId, orgId)
                .eq(WecomConversationUserState::getUserId, userId)
                .set(WecomConversationUserState::getMarkedUnread, 0)
                .set(WecomConversationUserState::getUpdatedAt, LocalDateTime.now()));
    }

    private boolean boolValue(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        String text = String.valueOf(value).trim();
        return "true".equalsIgnoreCase(text) || "1".equals(text) || "yes".equalsIgnoreCase(text);
    }

    /** 聊天内容全文搜索（当前企业主体，最多 50 条） */
    public List<Map<String, Object>> searchMessages(Long orgId, String keyword, int limit) {
        String kw = safe(keyword).trim();
        if (kw.isEmpty()) {
            return List.of();
        }
        int max = Math.min(Math.max(limit, 1), 50);
        String currentCorp = currentCorpId(orgId);
        LambdaQueryWrapper<WecomMessage> query = new LambdaQueryWrapper<WecomMessage>()
                .eq(WecomMessage::getOrgId, orgId)
                .like(WecomMessage::getContent, kw)
                .orderByDesc(WecomMessage::getId)
                .last("limit " + max);
        if (notBlank(currentCorp)) {
            query.eq(WecomMessage::getCorpId, currentCorp);
        }
        List<WecomMessage> rows = messageMapper.selectList(query);
        List<Map<String, Object>> result = new ArrayList<>();
        for (WecomMessage msg : rows) {
            WecomConversation conv = findConversation(orgId, msg.getExternalUserId(), msg.getOpenKfId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", msg.getId());
            row.put("externalUserId", msg.getExternalUserId());
            row.put("openKfId", safe(msg.getOpenKfId()));
            row.put("corpId", safe(msg.getCorpId()));
            row.put("nickname", conv != null && notBlank(conv.getNickname()) ? conv.getNickname()
                    : "微信客户 " + tail(safe(msg.getExternalUserId())));
            row.put("direction", safe(msg.getDirection()));
            row.put("content", safe(msg.getContent()));
            row.put("sendTime", msg.getSendTime());
            result.add(row);
        }
        return result;
    }

    public Map<String, Object> syncAll(Long orgId) {
        WecomConfig config = requireChatConfig(orgId);
        String token = accessToken(config);
        refreshKfAccounts(config, token, orgId);
        List<WecomKf> kfs;
        if (providerManaged(config)) {
            // 服务商模式下只同步当前被授权企业的客服账号，避免拿服务商 token 扫旧自营账号报 95000
            Set<String> allowedKfIds = providerKfAccountIds(token);
            kfs = kfMapper.selectList(new LambdaQueryWrapper<WecomKf>()
                            .eq(WecomKf::getOrgId, orgId)
                            .and(w -> w.isNull(WecomKf::getDisabled).or().eq(WecomKf::getDisabled, 0))).stream()
                    .filter(kf -> allowedKfIds.contains(kf.getOpenKfId()))
                    .toList();
            if (kfs.isEmpty()) {
                log.warn("wecom provider sync skipped: no matching kf accounts org={} allowed={}", orgId, allowedKfIds);
            }
        } else {
            kfs = kfMapper.selectList(new LambdaQueryWrapper<WecomKf>()
                    .eq(WecomKf::getOrgId, orgId)
                    .and(w -> w.isNull(WecomKf::getDisabled).or().eq(WecomKf::getDisabled, 0)));
        }

        int saved = 0;
        int replied = 0;
        int failed = 0;
        boolean hasMore = false;
        List<String> errors = new ArrayList<>();
        for (WecomKf kf : kfs) {
            try {
                SyncOutcome outcome = syncKf(config, token, orgId, kf.getOpenKfId(), null, kf);                saved += outcome.saved();
                replied += outcome.replied();
                failed += outcome.failed();
                hasMore = hasMore || outcome.hasMore();
                if (outcome.error() != null) {
                    errors.add(kfName(orgId, kf.getOpenKfId()) + "：" + outcome.error());
                }
                // 消息多于一页时继续拉，否则历史里的「进入会话」事件会漏掉，扫码线索统计不上
                int extraPages = 0;
                while (outcome.hasMore() && extraPages < 4) {
                    outcome = syncKf(config, token, orgId, kf.getOpenKfId(), null, kf);
                    saved += outcome.saved();
                    replied += outcome.replied();
                    failed += outcome.failed();
                    if (outcome.error() != null) {
                        errors.add(kfName(orgId, kf.getOpenKfId()) + "：" + outcome.error());
                    }
                    extraPages++;
                }
            } catch (BizException e) {
                errors.add(kfName(orgId, kf.getOpenKfId()) + "：" + e.getMessage());
            }
        }
        backfillConversationKf(orgId, config.getOpenKfId());
        rebuildConversations(orgId, config.getOpenKfId());
        backfillMessageKf(orgId, config.getOpenKfId());
        purgeEmptyConversations(orgId);
        config.setLastSyncAt(LocalDateTime.now());
        configMapper.updateById(config);
        fillNicknames(config, token, orgId);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("saved", saved);
        result.put("autoReplied", replied);
        result.put("autoFailed", failed);
        result.put("hasMore", hasMore);
        result.put("errors", errors);
        result.put("kfCount", kfs.size());
        result.put("lastSyncAt", config.getLastSyncAt());
        return result;
    }

    private Set<String> providerKfAccountIds(String token) {
        Set<String> ids = new LinkedHashSet<>();
        try {
            int offset = 0;
            for (int page = 0; page < 10; page++) {
                ObjectNode body = objectMapper.createObjectNode();
                body.put("offset", offset);
                body.put("limit", 100);
                JsonNode data = callPost(token, "/kf/account/list", body);
                JsonNode list = data.path("account_list");
                if (!list.isArray() || list.isEmpty()) {
                    break;
                }
                for (JsonNode node : list) {
                    String id = node.path("open_kfid").asText("");
                    if (notBlank(id)) {
                        ids.add(id);
                    }
                }
                if (list.size() < 100) {
                    break;
                }
                offset += list.size();
            }
        } catch (Exception e) {
            log.warn("wecom provider kf account list failed: {}", e.getMessage());
        }
        return ids;
    }

    private void sendWelcome(WecomConfig config, String token, Long orgId, String openKfId,
                             String externalUserId, String welcomeCode) {
        // 优先使用客服账号单独配置的欢迎语；未配置时回落到机构全局欢迎语
        String content = resolveWelcomeMessage(orgId, openKfId, config);
        if (content.isBlank()) {
            return;
        }
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("code", welcomeCode);
            body.put("msgtype", "text");
            body.putObject("text").put("content", content);
            JsonNode data = callPost(token, "/kf/send_msg_on_event", body);
            WecomMessage message = new WecomMessage();
            message.setOrgId(orgId);
            message.setExternalUserId(externalUserId);
            message.setOpenKfId(openKfId);
            message.setDirection("OUT");
            message.setMsgType("text");
            message.setContent(content);
            String msgId = data.path("msgid").asText("");
            message.setMsgId(msgId.isBlank() ? "welcome-" + UUID.randomUUID() : msgId);
            message.setAutoReply(1);
            message.setSendTime(LocalDateTime.now());
            message.setCreatedAt(LocalDateTime.now());
            messageMapper.insert(message);
            touchConversation(orgId, externalUserId, openKfId, content,
                    message.getSendTime(), false);
        } catch (Exception e) {
            log.warn("wecom welcome message failed: {}", e.getMessage());
        }
    }

    private String resolveWelcomeMessage(Long orgId, String openKfId, WecomConfig config) {
        String fallback = sanitizeWelcomeMessage(config == null ? null : config.getWelcomeMessage());
        if (orgId == null || !notBlank(openKfId)) {
            return fallback;
        }
        WecomKf kf = kfMapper.selectOne(new LambdaQueryWrapper<WecomKf>()
                .eq(WecomKf::getOrgId, orgId)
                .eq(WecomKf::getOpenKfId, openKfId)
                .last("limit 1"));
        if (kf != null && notBlank(kf.getAiConfigJson())) {
            try {
                Map<String, Object> saved = objectMapper.readValue(kf.getAiConfigJson(), Map.class);
                String perAccount = saved == null ? ""
                        : sanitizeWelcomeMessage(Objects.toString(saved.get("welcomeMessage"), ""));
                if (notBlank(perAccount)) {
                    return perAccount;
                }
            } catch (Exception e) {
                log.warn("parse wecom ai config welcome failed: {}", e.getMessage());
            }
        }
        return fallback;
    }

    /**
     * 历史版本曾把「家长首次进入客服会话时自动发送（48 小时内仅可发送一次）」说明文字误存为欢迎语，
     * 这里统一兜底剔除，避免真的发给家长或回显到输入框。
     */
    private String sanitizeWelcomeMessage(String text) {
        if (text == null) {
            return "";
        }
        String trimmed = text.trim();
        if (trimmed.contains("家长首次进入客服会话时自动发送")
                && trimmed.contains("48 小时内仅可发送一次")) {
            return "";
        }
        return trimmed;
    }

    private record SyncOutcome(int saved, int replied, int failed, boolean hasMore, String error) {
    }

    /**
     * 历史会话补齐客服归属
     */
    private void backfillConversationKf(Long orgId, String defaultKfId) {
        if (!notBlank(defaultKfId)) {
            return;
        }
        List<WecomConversation> legacy = conversationMapper.selectList(new LambdaQueryWrapper<WecomConversation>()
                .eq(WecomConversation::getOrgId, orgId)
                .and(w -> w.isNull(WecomConversation::getOpenKfId).or().eq(WecomConversation::getOpenKfId, "")));
        for (WecomConversation conversation : legacy) {
            WecomMessage last = messageMapper.selectOne(new LambdaQueryWrapper<WecomMessage>()
                    .eq(WecomMessage::getOrgId, orgId)
                    .eq(WecomMessage::getExternalUserId, conversation.getExternalUserId())
                    .isNotNull(WecomMessage::getOpenKfId)
                    .orderByDesc(WecomMessage::getId).last("limit 1"));
            conversation.setOpenKfId(last != null && notBlank(last.getOpenKfId())
                    ? last.getOpenKfId() : defaultKfId);
            conversationMapper.updateById(conversation);
        }
    }

    private SyncOutcome syncKf(WecomConfig config, String token, Long orgId,
                               String openKfId, String callbackToken, WecomKf kf) {
        String lockKey = orgId + ":" + openKfId;
        Object lock = syncLocks[Math.floorMod(lockKey.hashCode(), syncLocks.length)];
        synchronized (lock) {
            return syncKfLocked(config, token, orgId, openKfId, callbackToken, kf);
        }
    }

    private SyncOutcome syncKfLocked(WecomConfig config, String token, Long orgId,
                                     String openKfId, String callbackToken, WecomKf kf) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("limit", 1000);
        body.put("voice_format", 0);
        body.put("open_kfid", openKfId);
        if (notBlank(callbackToken)) {
            body.put("token", callbackToken);
        } else if (kf != null && notBlank(kf.getSyncCursor())) {
            body.put("cursor", kf.getSyncCursor());
        }

        JsonNode data = callPostRetry(token, "/kf/sync_msg", body);
        int saved = 0;
        Set<String> incomingUsers = new LinkedHashSet<>();
        for (JsonNode msg : data.path("msg_list")) {
            String msgId = msg.path("msgid").asText();
            String externalUserId = msg.path("external_userid").asText();
            String type = msg.path("msgtype").asText("text");
            // 进入会话事件可能没有 msgid，必须在消息去重之前处理，否则扫码进来永远建不了线索
            if ("event".equals(type)) {
                JsonNode event = msg.path("event");
                String eventType = event.path("event_type").asText("");
                // 联合版事件（session_status_change / servicer_status_change）的 open_kfid / external_userid 在 event 内，
                // msg_list 顶层不一定返回，这里兼容读取并用回调的 openKfId 兜底
                String eventKfId = notBlank(event.path("open_kfid").asText(""))
                        ? event.path("open_kfid").asText("") : openKfId;
                String eventExternalUserId = notBlank(event.path("external_userid").asText(""))
                        ? event.path("external_userid").asText("") : externalUserId;
                String welcomeCode = event.path("welcome_code").asText("");
                if ("enter_session".equals(eventType)) {
                    if (!notBlank(eventExternalUserId)) {
                        continue;
                    }
                    String sceneParam = event.path("scene_param").asText("");
                    log.info("wecom enter_session org={} external={} scene={}", orgId, eventExternalUserId, sceneParam);
                    attributeChannel(orgId, eventExternalUserId, sceneParam);
                    if (notBlank(welcomeCode)) {
                        sendWelcome(config, token, orgId, eventKfId, eventExternalUserId, welcomeCode);
                    }
                } else if ("msg_send_fail".equals(eventType)) {
                    // 接口返回成功 ≠ 送达：监听发送失败事件，把对应消息在平台标记为发送失败
                    String failMsgId = event.path("fail_msgid").asText("");
                    int failType = event.path("fail_type").asInt(0);
                    if (notBlank(failMsgId)) {
                        markMessageStatus(orgId, failMsgId, "FAILED", failType <= 0 ? null : failType);
                    }
                    log.warn("wecom msg_send_fail event external={} msgid={} failType={}",
                            eventExternalUserId, failMsgId, failType);
                } else if ("user_recall_msg".equals(eventType)) {
                    // 家长撤回消息：把被撤回的消息在平台标记为已撤回
                    String recallMsgId = event.path("msgid").asText("");
                    if (!notBlank(recallMsgId)) {
                        recallMsgId = event.path("recall_msgid").asText("");
                    }
                    if (!notBlank(recallMsgId)) {
                        recallMsgId = msg.path("msgid").asText("");
                    }
                    if (notBlank(recallMsgId)) {
                        markMessageStatus(orgId, recallMsgId, "RECALLED", null);
                    }
                    log.info("wecom user_recall_msg event external={} msgid={}", eventExternalUserId, recallMsgId);
                } else if ("session_status_change".equals(eventType)) {
                    handleSessionStatusChange(orgId, token, eventKfId, eventExternalUserId, event);
                } else if ("servicer_status_change".equals(eventType)) {
                    // 接待人员接待状态变更：直接失效该客服账号的接待人员缓存，下次分配实时拉取
                    // 注意事件里 status 编码为 1 接待中 / 2 停止接待，与 servicer/list 的 0/1 不同，缓存失效后统一按 list 口径
                    invalidateServicerCache(orgId, eventKfId);
                    String servicerUserId = event.path("servicer_userid").asText("");
                    if (!notBlank(servicerUserId)) {
                        servicerUserId = event.path("userid").asText("");
                    }
                    log.info("wecom servicer_status_change org={} kf={} servicer={} status={}",
                            orgId, eventKfId, servicerUserId, event.path("status").asInt(0));
                } else if (notBlank(eventType)) {
                    log.debug("wecom event ignored org={} type={}", orgId, eventType);
                }
                continue;
            }
            if (msgId.isBlank() || exists(orgId, msgId)) {
                continue;
            }
            if (!notBlank(externalUserId)) {
                continue;
            }
            int origin = msg.path("origin").asInt(5);
            String content = contentOf(msg, type);
            LocalDateTime sendTime = msg.has("send_time")
                    ? LocalDateTime.ofInstant(Instant.ofEpochSecond(msg.path("send_time").asLong()),
                    ZoneId.systemDefault())
                    : LocalDateTime.now();

            WecomMessage message = new WecomMessage();
            message.setOrgId(orgId);
            message.setExternalUserId(externalUserId);
            message.setOpenKfId(openKfId);
            message.setDirection(origin == 3 ? "IN" : "OUT");
            message.setMsgType(type);
            message.setContent(content);
            if (origin == 5) {
                // 联合版：接待人员在企业微信客户端发出的消息（origin=5），标记发送人；
                // 通过发送接口发出的消息 sync_msg 拉不到，已在发送成功时本地落库
                String servicerUserId = msg.path("servicer_userid").asText("");
                String senderName = "";
                if (notBlank(servicerUserId)) {
                    SysUser staff = mapServicerToStaff(orgId, servicerUserId, "");
                    senderName = staff != null && notBlank(staff.getName())
                            ? staff.getName() : memberName(token, servicerUserId);
                }
                message.setSenderName(notBlank(senderName) ? senderName : "企微接待人员");
            }
            if (List.of("image", "voice", "video", "file").contains(type)) {
                attachIncomingMedia(message, msg, type, token, orgId);
            }
            message.setMsgId(msgId);
            message.setAutoReply(0);
            message.setSendTime(sendTime);
            message.setCreatedAt(LocalDateTime.now());
            messageMapper.insert(message);
            saved++;
            touchConversation(orgId, externalUserId, openKfId, content, sendTime, origin == 3);
            if (origin == 3) {
                // 入站消息命中高风险词立即生成待办，不用等质检
                qualityService.alertIncoming(orgId, externalUserId, content, sendTime);
                incomingUsers.add(externalUserId);
            }
        }

        String nextCursor = data.path("next_cursor").asText("");
        if (kf != null) {
            if (notBlank(nextCursor)) {
                kf.setSyncCursor(nextCursor);
            }
            kf.setLastSyncAt(LocalDateTime.now());
            kfMapper.updateById(kf);
        }

        int replied = 0;
        int failed = 0;
        String autoError = null;
        if (config.getAutoReply() != null && config.getAutoReply() == 1) {
            // 同步时顺带补回 24 小时内仍待回复的会话：上限截断或 AI 调用失败后，点同步还能补发
            List<WecomConversation> pending = conversationMapper.selectList(new LambdaQueryWrapper<WecomConversation>()
                    .eq(WecomConversation::getOrgId, orgId)
                    .eq(WecomConversation::getOpenKfId, openKfId)
                    .eq(WecomConversation::getReplyStatus, REPLY_PENDING)
                    .ge(WecomConversation::getLastMessageTime, LocalDateTime.now().minusHours(24)));
            for (WecomConversation conversation : pending) {
                if (notBlank(conversation.getExternalUserId())) {
                    incomingUsers.add(conversation.getExternalUserId());
                }
            }
            for (String externalUserId : incomingUsers) {
                try {
                    if (autoReply(config, token, orgId, openKfId, externalUserId)) {
                        replied++;
                    }
                } catch (Exception e) {
                    failed++;
                    autoError = e.getMessage();
                    log.warn("wecom auto reply failed for {}: {}", externalUserId, e.getMessage());
                }
            }
        }
        return new SyncOutcome(saved, replied, failed, data.path("has_more").asInt(0) == 1, autoError);
    }

    private void refreshKfAccounts(WecomConfig config, String token, Long orgId) {
        JsonNode data = callPost(token, "/kf/account/list", objectMapper.createObjectNode()
                .put("offset", 0).put("limit", 100));
        String currentCorp = currentCorpId(orgId);
        String currentMode = currentAccessMode(orgId);
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode node : data.path("account_list")) {
            String openKfId = node.path("openkfid").asText();
            String name = node.path("name").asText("");
            if (!notBlank(openKfId)) {
                continue;
            }
            seen.add(openKfId);
            WecomKf kf = kfMapper.selectOne(new LambdaQueryWrapper<WecomKf>()
                    .eq(WecomKf::getOrgId, orgId).eq(WecomKf::getOpenKfId, openKfId).last("limit 1"));
            if (kf == null) {
                kf = new WecomKf();
                kf.setOrgId(orgId);
                kf.setCorpId(currentCorp);
                kf.setAccessMode(currentMode);
                kf.setOpenKfId(openKfId);
                kf.setName(name);
                kf.setDisabled(0);
                kfMapper.insert(kf);
            } else {
                boolean changed = false;
                if (notBlank(name) && !name.equals(kf.getName())) {
                    kf.setName(name);
                    changed = true;
                }
                if (kf.getDisabled() != null && kf.getDisabled() == 1) {
                    kf.setDisabled(0);
                    changed = true;
                }
                if (notBlank(currentCorp) && !currentCorp.equalsIgnoreCase(safe(kf.getCorpId()))) {
                    kf.setCorpId(currentCorp);
                    kf.setAccessMode(currentMode);
                    changed = true;
                }
                if (changed) {
                    kfMapper.updateById(kf);
                }
            }
        }
        // 远端已不存在的本地账号：停用并清游标；历史上自动补出来的占位「默认客服」直接清理，不再制造假账号
        List<WecomKf> localAll = kfMapper.selectList(new LambdaQueryWrapper<WecomKf>()
                .eq(WecomKf::getOrgId, orgId));
        for (WecomKf kf : localAll) {
            if (seen.contains(kf.getOpenKfId())) {
                continue;
            }
            boolean placeholder = "默认客服".equals(safe(kf.getName()))
                    && (kf.getOpenKfId() == null || !kf.getOpenKfId().startsWith("wk"));
            if (placeholder) {
                kfMapper.deleteById(kf.getId());
                log.info("wecom kf removed stale placeholder org={} kf={}", orgId, kf.getOpenKfId());
            } else if (kf.getDisabled() == null || kf.getDisabled() != 1
                    || notBlank(kf.getSyncCursor())) {
                kfMapper.update(null, new LambdaUpdateWrapper<WecomKf>()
                        .eq(WecomKf::getId, kf.getId())
                        .set(WecomKf::getDisabled, 1)
                        .set(WecomKf::getSyncCursor, null));
                log.info("wecom kf disabled (not in remote account list) org={} kf={}", orgId, kf.getOpenKfId());
            }
        }
        // 默认客服账号失效或为空时自动修复为远端第一个可用账号，避免筛选里出现不存在的「默认客服」
        if (!seen.isEmpty() && (notBlank(config.getOpenKfId()) ? !seen.contains(config.getOpenKfId()) : true)) {
            String previous = safe(config.getOpenKfId());
            String repaired = seen.iterator().next();
            config.setOpenKfId(repaired);
            configMapper.updateById(config);
            log.info("wecom default open_kf_id repaired org={} from={} to={}", orgId, previous, repaired);
        } else if (seen.isEmpty() && notBlank(config.getOpenKfId())
                && !config.getOpenKfId().startsWith("wk")) {
            config.setOpenKfId("");
            configMapper.updateById(config);
        }
    }

    /**
     * 对一个待回复会话执行 AI 自动接待，返回是否成功发出
     */
    private boolean autoReply(WecomConfig config, String token, Long orgId,
                              String openKfId, String externalUserId) {
        synchronized (conversationLock(orgId, openKfId, externalUserId)) {
            return autoReplySerialized(config, token, orgId, openKfId, externalUserId);
        }
    }

    /**
     * 计算本轮自动回复还能发几条：微信客服限制家长每条消息后同一客服最多连续发 5 条，
     * 这里扣除本轮已发出的全部消息（含人工回复、提醒），并预留 1 条给人工/提醒。
     */
    private int autoReplyBudget(Long orgId, String externalUserId, String openKfId, int reserve) {
        WecomMessage lastIn = messageMapper.selectOne(new LambdaQueryWrapper<WecomMessage>()
                .eq(WecomMessage::getOrgId, orgId)
                .eq(WecomMessage::getExternalUserId, externalUserId)
                .eq(WecomMessage::getDirection, "IN")
                .eq(notBlank(openKfId), WecomMessage::getOpenKfId, openKfId)
                .orderByDesc(WecomMessage::getSendTime)
                .orderByDesc(WecomMessage::getId)
                .last("limit 1"));
        if (lastIn == null || lastIn.getSendTime() == null) {
            return Math.max(0, WECOM_TURN_MESSAGE_LIMIT - reserve);
        }
        long used = messageMapper.selectCount(new LambdaQueryWrapper<WecomMessage>()
                .eq(WecomMessage::getOrgId, orgId)
                .eq(WecomMessage::getExternalUserId, externalUserId)
                .eq(WecomMessage::getDirection, "OUT")
                .eq(notBlank(openKfId), WecomMessage::getOpenKfId, openKfId)
                .ge(WecomMessage::getSendTime, lastIn.getSendTime()));
        return Math.max(0, WECOM_TURN_MESSAGE_LIMIT - reserve - (int) used);
    }

    private boolean autoReplySerialized(WecomConfig config, String token, Long orgId,
                                        String openKfId, String externalUserId) {
        WecomConversation conversation = findConversation(orgId, externalUserId, openKfId);
        if (conversation == null) {
            return false;
        }
        if (!REPLY_PENDING.equals(conversation.getReplyStatus())) {
            return false;
        }
        // 仅对最近 10 分钟内的家长消息自动回复：服务商首次授权/清游标后同步历史消息时，
        // 不能拿 AI 去回复几天前的历史会话，避免骚扰客户和浪费额度
        WecomMessage latestIn = messageMapper.selectOne(new LambdaQueryWrapper<WecomMessage>()
                .eq(WecomMessage::getOrgId, orgId)
                .eq(WecomMessage::getExternalUserId, externalUserId)
                .eq(WecomMessage::getDirection, "IN")
                .eq(notBlank(openKfId), WecomMessage::getOpenKfId, openKfId)
                .orderByDesc(WecomMessage::getSendTime)
                .orderByDesc(WecomMessage::getId)
                .last("limit 1"));
        int freshMinutes = config.getAutoReplyFreshMinutes() == null || config.getAutoReplyFreshMinutes() <= 0
                ? 10 : config.getAutoReplyFreshMinutes();
        if (latestIn == null || latestIn.getSendTime() == null
                || latestIn.getSendTime().isBefore(LocalDateTime.now().minusMinutes(freshMinutes))) {
            log.info("auto reply skipped, latest inbound too old external={} kf={} sendTime={} freshMinutes={} reason=STALE_INBOUND",
                    externalUserId, openKfId, latestIn == null ? null : latestIn.getSendTime(), freshMinutes);
            return false;
        }
        WecomKf kf = kfMapper.selectOne(new LambdaQueryWrapper<WecomKf>()
                .eq(WecomKf::getOrgId, orgId)
                .eq(WecomKf::getOpenKfId, openKfId)
                .last("limit 1"));
        if (kf != null && kf.getAiEnabled() != null && kf.getAiEnabled() == 0) {
            log.info("auto reply disabled for kf {}", openKfId);
            return false;
        }
        boolean standaloneMode = standalone(config);
        if (!standaloneMode) {
            // 联合版：会话转人工（3）或进入待接入池（2）后 AI 暂停；
            // 主动回查兜底：企微接待人员接待的会话若 service_state 已不再是 3（事件丢失），清掉本地人工状态，条件用 !=3
            Integer serviceState = serviceStateValue(token, openKfId, externalUserId);
            if (notBlank(conversation.getHandoffServicerUserId())
                    && serviceState != null && serviceState != 3) {
                clearWecomHumanHandoff(conversation.getId(), conversation);
            }
            if (serviceState != null && (serviceState == 3 || serviceState == 2)) {
                log.info("auto reply skipped, conversation in human service state={} external={} kf={}",
                        serviceState, externalUserId, openKfId);
                // 人工接待中不再反复重试，标记为已回复；家长后续再发消息时会重新置为待回复并再校验状态
                touchReplyStatus(conversation.getId(), REPLY_DONE);
                return false;
            }
        }
        // 平台内转人工状态：独立版，或联合版无接待人员走平台内转人工时，待认领 / 人工接待 / 人工已结束期间 AI 暂停
        if (notBlank(conversation.getHandoffStatus())
                && !HANDOFF_AI.equals(conversation.getHandoffStatus())) {
            log.info("auto reply skipped, platform handoff status={} external={} kf={}",
                    conversation.getHandoffStatus(), externalUserId, openKfId);
            return false;
        }
        int max = kf != null && kf.getAiMax() != null && kf.getAiMax() > 0
                ? kf.getAiMax()
                : (config.getAutoReplyMax() == null ? 15 : config.getAutoReplyMax());
        // 日上限按「家长 + 客服会话」统计自动回复轮次：只计每轮首条 AI 回复，
        // 不把多气泡续条、风险拦截、欢迎语、链接引导文案和链接卡片算进去
        LambdaQueryWrapper<WecomMessage> capQuery = new LambdaQueryWrapper<WecomMessage>()
                .eq(WecomMessage::getOrgId, orgId)
                .eq(WecomMessage::getExternalUserId, externalUserId)
                .eq(WecomMessage::getDirection, "OUT")
                .eq(WecomMessage::getAutoTurn, 1)
                .ge(WecomMessage::getSendTime, LocalDate.now().atStartOfDay());
        if (notBlank(openKfId)) {
            capQuery.eq(WecomMessage::getOpenKfId, openKfId);
        }
        long todayCount = messageMapper.selectCount(capQuery);
        if (todayCount >= max) {
            log.info("auto reply skipped, daily cap {} reached for {} kf={}", max, externalUserId, openKfId);
            return false;
        }

        List<WecomMessage> history = messages(orgId, externalUserId, openKfId);
        // 家长发来的图片/表情包先做视觉识别，把画面内容写进上下文，避免 AI 回复「图片看不太清楚」
        Map<Long, String> imageNotes = describeIncomingImages(orgId, token, history);
        List<String> lines = history.stream()
                .map(m -> ("IN".equals(m.getDirection()) ? "家长：" : "机构：")
                        + imageNotes.getOrDefault(m.getId(), m.getContent()))
                .toList();
        String name = notBlank(conversation.getNickname()) ? conversation.getNickname() : externalUserId;
        Map<String, Object> policy = aiPolicy(kf);

        String lastParent = "";
        for (int i = lines.size() - 1; i >= 0; i--) {
            if (lines.get(i).startsWith("家长：")) {
                lastParent = lines.get(i).substring(3);
                break;
            }
        }
        // 意向判定看最近一段家长消息窗口，避免前一轮的「价格 / 试听」被最后一句闲聊盖掉
        List<String> recentParents = recentParentMessages(history);
        if (recentParents.isEmpty() && notBlank(lastParent)) {
            recentParents = List.of(lastParent);
        }
        // 企微限制家长每条消息后客服最多连续发 5 条：AI 只使用剩余额度；
        // 联合版预留 1 条给人工/提醒，独立版需人工接手的概率更高，强制预留 2 条给平台坐席
        int reserve = standaloneMode ? 2 : AUTO_REPLY_RESERVE;
        ReplyBudget budget = new ReplyBudget(autoReplyBudget(orgId, externalUserId, openKfId, reserve), lastParent);
        // 1. 命中转人工关键词：不做 AI 发挥，直接安抚并真实转接到人工接待
        if (hitKeyword(lastParent, stringList(policy.get("handoffKeywords")))) {
            String reply = safeText(policy.get("handoffReply"), "收到，我请人工老师马上为您跟进，请稍等～");
            boolean sent = deliverAutoReply(config, token, orgId, openKfId, externalUserId, conversation,
                    List.of(reply), true, budget);
            Lead boundLead = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                    .eq(Lead::getOrgId, orgId)
                    .eq(Lead::getExternalUserId, externalUserId)
                    .eq(Lead::getDeleted, 0)
                    .orderByDesc(Lead::getId)
                    .last("limit 1"));
            Long handoffAgent = null;
            boolean handed = false;
            boolean platformHanded = false;
            if (standaloneMode) {
                // 独立版：没有企微接待人员/转接接口，改走平台内转人工，AI 暂停并由平台坐席回复
                handoffAgent = platformHandoff(orgId, conversation, openKfId, externalUserId,
                        boundLead, lastParent, "关键词转人工");
                handed = true;
                platformHanded = true;
                appendConversationStage(conversation.getId(), "待人工", "已转人工");
            } else {
                // 联合版：按修正方案在企微接待人员中自动分配（接待中 + wecom_userid 映射）；
                // 完全没有接待人员时不调用 trans(2)，直接走平台内转人工
                WecomHandoffResult result = autoTransferToHuman(token, orgId, openKfId, externalUserId,
                        conversation, boundLead, lastParent);
                if (result.handled()) {
                    handed = true;
                    platformHanded = result.platformHandoff();
                    handoffAgent = result.agentId();
                    appendConversationStage(conversation.getId(), "待人工", "已转人工");
                }
            }
            if (sent || platformHanded) {
                String brief = lastParent.length() > 300 ? lastParent.substring(0, 300) : lastParent;
                Long assignee = handoffAgent != null ? handoffAgent
                        : (boundLead == null ? null : boundLead.getOwnerId());
                todoService.createIfAbsent(orgId, null, "AI_HANDOFF", "AI 转人工：家长需要顾问跟进",
                        "家长消息：" + brief, "WECOM", conversation.getId(), assignee,
                        java.time.LocalDateTime.now().plusHours(2));
            }
            return sent;
        }
        // 2. 非服务时间：发一条留言提示，不消耗模型调用
        String hours = safeText(policy.get("activeHours"), "");
        if (notBlank(hours) && !inServiceHours(hours)) {
            String off = safeText(policy.get("offHoursReply"), "");
            if (!notBlank(off)) {
                off = "现在不在接待时间（" + hours + "），我先记下您的问题，老师上线后第一时间回复您～";
            }
            return deliverAutoReply(config, token, orgId, openKfId, externalUserId, conversation,
                    List.of(off), true, budget);
        }

        KnowledgeBuild knowledge = replyKnowledge(config, kf, orgId, externalUserId, policy);
        com.qiming.ai.ai.AiService.WecomReply generated;
        try {
            generated = aiService.wecomReplyMessages(name, lines, knowledge.text(), policy);
        } catch (Exception e) {
            log.warn("ai auto reply generation failed: {}", e.getMessage());
            return false;
        }
        List<String> replies = generated == null ? null : generated.messages();
        if (replies == null || replies.isEmpty()) {
            return false;
        }
        if (standaloneMode && replies.size() > 2) {
            // 独立版 5 条额度与人工坐席共享：单轮 AI 最多回 2 条，避免把人工回复额度用光
            replies = new ArrayList<>(replies.subList(0, 2));
        }
        boolean sent = deliverAutoReply(config, token, orgId, openKfId, externalUserId, conversation,
                replies, true, budget);
        if (sent) {
            for (int i = lines.size() - 1; i >= 0; i--) {
                if (lines.get(i).startsWith("家长：")) {
                    knowledgeService.touchHits(orgId, lines.get(i).substring(3));
                    break;
                }
            }
            maybeRefreshMemory(conversation, orgId, externalUserId, openKfId);
            // 意向命中后发报名链接：任何异常只回滚链接步骤，文字回复已经发出不受影响
            try {
                maybeSendLink(config, token, orgId, openKfId, externalUserId, conversation, kf,
                        policy, lastParent, recentParents, generated, budget);
            } catch (Exception e) {
                log.warn("wecom ai link failed org={} external={}: {}", orgId, externalUserId, e.getMessage());
            }
        }
        return sent;
    }

    /** 最近家长消息窗口：最多 6 条、24 小时内，用于强/弱意向与抑制词判定 */
    private List<String> recentParentMessages(List<WecomMessage> history) {
        if (history == null || history.isEmpty()) {
            return List.of();
        }
        LocalDateTime since = LocalDateTime.now().minusHours(24);
        List<String> window = new ArrayList<>();
        for (int i = history.size() - 1; i >= 0 && window.size() < 6; i--) {
            WecomMessage message = history.get(i);
            if (!"IN".equals(message.getDirection())) {
                continue;
            }
            if (message.getSendTime() != null && message.getSendTime().isBefore(since)) {
                break;
            }
            if (notBlank(message.getContent())) {
                window.add(message.getContent().trim());
            }
        }
        Collections.reverse(window);
        return window;
    }

    /**
     * 识别最近家长发来的图片/表情包：调用视觉模型给出客观描述，供自动回复自然承接；
     * 识别失败时给中性占位，避免 AI 回复「图片内容看不太清楚」这类暴露机器人的话。
     */
    private Map<Long, String> describeIncomingImages(Long orgId, String token, List<WecomMessage> history) {
        Map<Long, String> notes = new LinkedHashMap<>();
        if (history == null || history.isEmpty()) {
            return notes;
        }
        LocalDateTime cutoff = LocalDateTime.now().minusHours(24);
        List<WecomMessage> images = new ArrayList<>();
        for (int i = history.size() - 1; i >= 0 && images.size() < 3; i--) {
            WecomMessage m = history.get(i);
            if (!"IN".equals(m.getDirection()) || !"image".equalsIgnoreCase(safe(m.getMsgType()))) {
                continue;
            }
            if (m.getSendTime() != null && m.getSendTime().isBefore(cutoff)) {
                break;
            }
            images.add(m);
        }
        Collections.reverse(images);
        for (WecomMessage m : images) {
            String cacheKey = orgId + ":" + (m.getId() != null ? m.getId() : safe(m.getMsgId()));
            String desc = imageDescCache.get(cacheKey);
            if (desc == null) {
                String dataUrl = messageImageDataUrl(orgId, token, m);
                if (dataUrl != null) {
                    try {
                        desc = aiService.describeWecomImage(dataUrl);
                    } catch (Exception e) {
                        log.warn("wecom image understand failed id={}: {}", m.getId(), e.getMessage());
                    }
                }
                desc = safe(desc).trim();
                if (!desc.isEmpty()) {
                    if (imageDescCache.size() > 800) {
                        imageDescCache.clear();
                    }
                    imageDescCache.put(cacheKey, desc);
                }
            }
            if (notBlank(desc)) {
                notes.put(m.getId(), "[图片：" + desc + "]");
            } else {
                notes.put(m.getId(), "[家长发来一张图片或表情包，请自然回应图片/表情传达的内容或情绪，不要说看不到、看不清或无法识别]");
            }
        }
        return notes;
    }

    private String messageImageDataUrl(Long orgId, String token, WecomMessage message) {
        try {
            byte[] bytes = null;
            LocalMedia local = readLocalMedia(orgId, message.getMediaPath());
            if (local != null) {
                bytes = local.bytes();
            }
            if ((bytes == null || bytes.length == 0) && notBlank(message.getMediaId())) {
                String useToken = notBlank(token) ? token : accessToken(requireConfig(orgId));
                bytes = downloadMedia(useToken, message.getMediaId());
            }
            if (bytes == null || bytes.length == 0 || bytes.length > 8L * 1024 * 1024) {
                return null;
            }
            String mime = imageMime(bytes);
            // GIF 表情包转成首帧 PNG，兼容只支持静态图的多模态模型
            if ("image/gif".equals(mime) || "image/webp".equals(mime)) {
                BufferedImage src = ImageIO.read(new ByteArrayInputStream(bytes));
                if (src != null) {
                    BufferedImage rgb = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
                    Graphics2D g = rgb.createGraphics();
                    try {
                        g.drawImage(src, 0, 0, Color.WHITE, null);
                    } finally {
                        g.dispose();
                    }
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    ImageIO.write(rgb, "png", out);
                    bytes = out.toByteArray();
                    mime = "image/png";
                }
            }
            return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes);
        } catch (Exception e) {
            log.warn("wecom image read failed id={}: {}", message.getId(), e.getMessage());
            return null;
        }
    }

    private String imageMime(byte[] b) {
        if (b.length >= 4 && (b[0] & 0xFF) == 0x89 && b[1] == 0x50 && b[2] == 0x4E && b[3] == 0x47) {
            return "image/png";
        }
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) {
            return "image/jpeg";
        }
        if (b.length >= 3 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F') {
            return "image/gif";
        }
        if (b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F') {
            return "image/webp";
        }
        return "image/jpeg";
    }

    private boolean deliverAutoReply(WecomConfig config, String token, Long orgId, String openKfId,
                                     String externalUserId, WecomConversation conversation, List<String> replies) {
        return deliverAutoReply(config, token, orgId, openKfId, externalUserId, conversation, replies, true, null);
    }

    private boolean deliverAutoReply(WecomConfig config, String token, Long orgId, String openKfId,
                                     String externalUserId, WecomConversation conversation, List<String> replies,
                                     boolean countTurn, ReplyBudget budget) {
        boolean sent = false;
        boolean firstCounted = false;
        boolean humanize = config == null || config.getHumanDelay() == null || config.getHumanDelay() != 0;
        for (String reply : replies) {
            if (!notBlank(reply)) {
                continue;
            }
            // AI 自动回复也要过风险词，命中 BLOCK 直接丢弃这条，并生成人工跟进待办，避免违规表述自动发出去
            if (qualityService.isBlocked(orgId, reply)) {
                log.warn("wecom auto reply blocked by risk word, org={} external={}", orgId, externalUserId);
                recordBlockedReplyHandoff(orgId, externalUserId, openKfId, conversation, reply);
                continue;
            }
            if (budget != null && !budget.take()) {
                log.info("wecom auto reply message skipped, turn budget exhausted org={} external={} kf={}",
                        orgId, externalUserId, openKfId);
                break;
            }
            if (humanize) {
                // 拟人化延迟：首条按家长消息长度思考，后续按上一条回复长度模拟打字，随机区间避免秒回
                boolean first = budget == null || budget.sentCount() == 0;
                String parent = budget == null ? "" : budget.parentContext();
                String previous = budget == null ? null : budget.lastReply();
                sleepQuietly(humanDelayMs(parent, previous, reply, first));
            }
            ObjectNode body = objectMapper.createObjectNode();
            body.put("touser", externalUserId);
            body.put("open_kfid", notBlank(openKfId) ? openKfId : config.getOpenKfId());
            body.put("msgtype", "text");
            body.putObject("text").put("content", reply);
            JsonNode data;
            try {
                data = callPostRetry(token, "/kf/send_msg", body);
            } catch (RuntimeException e) {
                if (budget != null) {
                    budget.refund();
                }
                throw e;
            }

            WecomMessage message = new WecomMessage();
            message.setOrgId(orgId);
            message.setExternalUserId(externalUserId);
            message.setOpenKfId(openKfId);
            message.setDirection("OUT");
            message.setMsgType("text");
            message.setContent(reply);
            String msgId = data.path("msgid").asText("");
            message.setMsgId(msgId.isBlank() ? "auto-" + UUID.randomUUID() : msgId);
            message.setAutoReply(1);
            message.setAutoTurn(countTurn && !firstCounted ? 1 : 0);
            message.setSendTime(LocalDateTime.now());
            message.setCreatedAt(LocalDateTime.now());
            messageMapper.insert(message);
            firstCounted = true;
            touchConversation(orgId, externalUserId, openKfId, reply, message.getSendTime(), false);
            if (budget != null) {
                budget.markSent(reply);
            }
            sent = true;
            if (!humanize) {
                // 关闭拟人化延迟时保持旧节奏，便于随时回滚
                sleepQuietly(320);
            }
        }
        if (sent) {
            // AI 自动回复只改会话状态：不动任何人的已读水位，人工未读该留的继续留
            touchReplyStatus(conversation.getId(), REPLY_AI);
        }
        return sent;
    }

    /**
     * 意向命中后发送试听报名链接：9 道硬门槛、频控、校区与归属解析、链接消息落库。
     * 任何异常都不影响已经发出的文字回复，失败时记 FAILED 台账。
     */
    private void maybeSendLink(WecomConfig config, String token, Long orgId, String openKfId,
                               String externalUserId, WecomConversation conversation, WecomKf kf,
                               Map<String, Object> policy, String lastParent, List<String> recentParents,
                               com.qiming.ai.ai.AiService.WecomReply generated, ReplyBudget budget) {
        // G1 链接开关
        if (!flag(policy.get("aiLinkEnabled"))) {
            return;
        }
        // 意向判定与试聊预览共用：抑制词一票否决；模型意向达阈值或关键词窗口命中
        int threshold = clampInt(policy.get("aiLinkIntentScore"), 70, 50, 95);
        String intent = generated == null ? null : generated.intent();
        int intentScore = generated == null ? 0 : generated.intentScore();
        if (!AiLinkIntent.triggered(recentParents, intent, intentScore, threshold)) {
            return;
        }
        Lead lead = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(Lead::getExternalUserId, externalUserId)
                .eq(Lead::getDeleted, 0)
                .orderByDesc(Lead::getId)
                .last("limit 1"));
        // G6 家长已报名 / 流失，或手机号已有在读学员：不发试听链接
        if (lead != null && ("SIGNED".equals(lead.getStage()) || "LOST".equals(lead.getStage()))) {
            return;
        }
        if (lead != null && notBlank(lead.getPhone())) {
            long active = studentMapper.selectCount(new LambdaQueryWrapper<Student>()
                    .eq(Student::getOrgId, orgId)
                    .eq(Student::getParentPhone, lead.getPhone())
                    .eq(Student::getStatus, "ACTIVE"));
            if (active > 0) {
                return;
            }
        }
        // G7 频控与去重
        if (linkFrequencyBlocked(orgId, externalUserId, openKfId, lastParent, policy)) {
            log.info("wecom ai link skipped by frequency org={} external={} kf={} lastParent={}",
                    orgId, externalUserId, openKfId, lastParent);
            return;
        }
        // 类型、可发资源、校区与归属：与试聊预览共用同一套计划
        AiLinkPlan plan = resolveAiLinkPlan(orgId, kf, lead, policy);
        if (plan == null) {
            return;
        }
        List<String> kinds = plan.kinds();
        ShopService.AiTrialTarget target = plan.target();
        Long campusId = plan.campusId();
        Long ownerId = plan.ownerId();
        int expireDays = plan.expireDays();
        int maxUses = plan.maxUses();
        String prefix = plan.prefix();
        boolean modelIntent = "TRIAL".equalsIgnoreCase(intent == null ? "" : intent.trim())
                && intentScore >= threshold;
        Long conversationId = conversation == null ? null : conversation.getId();
        String nickname = conversation == null || !notBlank(conversation.getNickname())
                ? externalUserId : conversation.getNickname();
        String triggerReason = modelIntent
                ? "模型 intent=TRIAL score=" + intentScore
                : "关键词命中最近 " + recentParents.size() + " 条家长消息";

        record LinkPayload(String kind, String token, String url, String title, String desc) {
        }

        try {
            // 企微单轮最多发 5 条：链接必须成组发送（BOTH 两条一起发），额度不够时整组跳过
            if (budget != null && budget.remaining() < kinds.size()) {
                log.info("wecom ai link skipped, turn budget insufficient org={} external={} kf={} remaining={} needed={}",
                        orgId, externalUserId, openKfId, budget.remaining(), kinds.size());
                return;
            }
            // 发送链接前的引导文案，走同一套风险词拦截；额度只够链接时不再发引导语
            if (notBlank(prefix) && !qualityService.isBlocked(orgId, prefix)
                    && (budget == null || budget.remaining() > kinds.size())) {
                deliverAutoReply(config, token, orgId, openKfId, externalUserId, conversation,
                        List.of(prefix), false, budget);
            }
            List<LinkPayload> payloads = new ArrayList<>();
            for (String kind : kinds) {
                if (WecomAiLink.KIND_SHOP.equals(kind)) {
                    payloads.add(new LinkPayload(kind, null, shopLink(orgId, ownerId, campusId),
                            shopLinkTitle(orgId, campusId), "查看课程与班次，在线提交报名"));
                } else {
                    TrialInvite invite = trialInviteService.createAiInvite(orgId, campusId, ownerId,
                            target.courseId(), target.teacherId(), expireDays, maxUses, externalUserId);
                    payloads.add(new LinkPayload(kind, invite.getToken(), trialUrl(invite.getToken()),
                            linkTitle(orgId, campusId), linkDescription(target)));
                }
            }
            LocalDateTime batchSentAt = LocalDateTime.now();
            boolean trialSent = false;
            boolean shopSent = false;
            int sentCount = 0;
            for (LinkPayload payload : payloads) {
                boolean sent = false;
                try {
                    sent = sendLinkMessage(config, token, orgId, openKfId, externalUserId, conversation,
                            payload.title(), payload.desc(), payload.url(), budget);
                } catch (Exception e) {
                    log.warn("wecom ai link send failed kind={} org={} external={}: {}",
                            payload.kind(), orgId, externalUserId, e.getMessage());
                }
                WecomAiLink link = new WecomAiLink();
                link.setOrgId(orgId);
                link.setConversationId(conversationId);
                link.setExternalUserId(externalUserId);
                link.setOpenKfId(openKfId);
                link.setLeadId(lead == null ? null : lead.getId());
                link.setKind(payload.kind());
                link.setToken(payload.token());
                link.setUrl(payload.url());
                link.setTitle(payload.title());
                link.setIntentScore(intentScore);
                link.setTriggerReason(triggerReason);
                link.setCreatedAt(LocalDateTime.now());
                if (sent) {
                    link.setStatus(WecomAiLink.STATUS_SENT);
                    // BOTH 的两条记录共用同一个发送时间，频控按「发送批次」计数而不是条数
                    link.setSentAt(batchSentAt);
                    sentCount++;
                    if (WecomAiLink.KIND_TRIAL.equals(payload.kind())) {
                        trialSent = true;
                    } else {
                        shopSent = true;
                    }
                } else {
                    link.setStatus(WecomAiLink.STATUS_FAILED);
                }
                aiLinkMapper.insert(link);
            }
            if (sentCount == 0) {
                return;
            }
            if (trialSent) {
                appendConversationStage(conversationId, "待试听", "已发报名链接");
            }
            if (shopSent) {
                appendConversationStage(conversationId, "待报名", "已发报名链接");
            }
            if (policy.get("aiLinkTodo") == null || flag(policy.get("aiLinkTodo"))) {
                String todoTitle;
                String todoContent;
                if (trialSent && shopSent) {
                    todoTitle = "AI 已发送试听与商城链接，跟进家长预约/报名";
                    todoContent = "家长：" + nickname + "；两条链接均已发送，可预约试听或直接报名";
                } else if (shopSent) {
                    todoTitle = "AI 已发送报名链接，跟进家长是否报名";
                    todoContent = "家长：" + nickname + "；链接可在线选课报名";
                } else {
                    todoTitle = "AI 已发送试听链接，跟进家长是否预约";
                    todoContent = "家长：" + nickname + "；链接有效期 " + expireDays + " 天";
                }
                todoService.createIfAbsent(orgId, campusId, "AI_TRIAL_LINK", todoTitle, todoContent,
                        "WECOM", conversationId, ownerId, LocalDateTime.now().plusHours(2));
            }
            // 配置页「发送后追加转人工待办」：单独建人工待办并写会话阶段
            if (flag(policy.get("aiLinkAfterSendHandoff"))) {
                String handoffTitle = "AI 已发报名链接，需人工跟进";
                String handoffContent = "家长：" + nickname + "；已发送"
                        + (trialSent && shopSent ? "试听与商城链接" : (shopSent ? "商城链接" : "试听链接"))
                        + "，请顾问尽快联系确认";
                todoService.createIfAbsent(orgId, campusId, "AI_HANDOFF", handoffTitle, handoffContent,
                        "WECOM", conversationId, ownerId, LocalDateTime.now().plusHours(2));
                if (standalone(config)) {
                    // 独立版没有企微转接，直接走平台内转人工，暂停 AI 并分配坐席
                    platformHandoff(orgId, conversation, openKfId, externalUserId, lead,
                            "AI 已发送报名链接，请人工跟进", "发送链接后转人工");
                } else {
                    // 联合版：按接待中 + wecom_userid 映射自动分配；无接待人员时转平台内人工
                    WecomConversation current = conversation != null ? conversation
                            : findConversation(orgId, externalUserId, openKfId);
                    if (current != null) {
                        WecomHandoffResult result = autoTransferToHuman(token, orgId, openKfId, externalUserId,
                                current, lead, "AI 已发送报名链接，请人工跟进");
                        if (!result.handled()) {
                            log.warn("wecom link handoff skipped org={} external={} kf={}",
                                    orgId, externalUserId, openKfId);
                        }
                    }
                }
                appendConversationStage(conversationId, "待人工", "已转人工");
            }
        } catch (Exception e) {
            log.warn("wecom ai link planning failed org={} external={}: {}", orgId, externalUserId, e.getMessage());
            throw e;
        }
    }

    /**
     * 链接计划：类型拆解、可发资源、校区与归属决策，正式发送与试聊预览共用，
     * 保证预览展示的链接与真实链路完全同源。
     */
    private record AiLinkPlan(List<String> kinds, ShopService.AiTrialTarget target, Long campusId,
                              Long ownerId, int expireDays, int maxUses, String prefix) {
    }

    /**
     * 解析可发链接计划：任一硬条件不满足返回 null，由调用方决定是提示还是跳过。
     * 试听要求有未满班级，商城要求有可报课程；BOTH 两类都要求，不静默降级。
     */
    private AiLinkPlan resolveAiLinkPlan(Long orgId, WecomKf kf, Lead lead, Map<String, Object> policy) {
        List<String> kinds = AiLinkIntent.linkKinds(safeText(policy.get("aiLinkType"), "TRIAL"));
        ShopService.AiTrialTarget target = kinds.contains(WecomAiLink.KIND_TRIAL)
                ? shopService.aiTrialTarget(orgId) : null;
        if (kinds.contains(WecomAiLink.KIND_TRIAL) && target == null) {
            log.info("wecom ai link skipped, no open class org={}", orgId);
            return null;
        }
        if (kinds.contains(WecomAiLink.KIND_SHOP)
                && shopService.aiKnowledge(orgId, false, 1).courseCount() == 0) {
            log.info("wecom ai link skipped, no shop course org={}", orgId);
            return null;
        }
        Long campusId = resolveLinkCampus(orgId, lead, kf);
        if (campusId == null) {
            log.info("wecom ai link skipped, no campus org={}", orgId);
            return null;
        }
        return new AiLinkPlan(kinds, target, campusId, resolveLinkOwner(lead, campusId, policy),
                clampInt(policy.get("aiLinkExpireDays"), 7, 1, 30),
                clampInt(policy.get("aiLinkMaxUses"), 3, 1, 5),
                safeText(policy.get("aiLinkPrefix"), "我把试听预约链接发您，选个方便的时间就行～"));
    }

    /** 商城链接标题：与试听链接区分，避免家长以为是同一条 */
    private String shopLinkTitle(Long orgId, Long campusId) {
        Org org = orgMapper.selectById(orgId);
        Campus campus = campusId == null ? null : campusMapper.selectById(campusId);
        String orgName = org == null || !notBlank(org.getName()) ? "课程" : org.getName();
        String campusName = campus == null ? "" : safe(campus.getName());
        return orgName + (campusName.isBlank() ? "" : " · " + campusName) + " 课程报名";
    }

    /** 商城链接：带来源与归属参数，服务端不信任这些参数，仅用于归因展示 */
    private String shopLink(Long orgId, Long ownerId, Long campusId) {
        return shopLink(orgId, ownerId, campusId, "AI_KF");
    }

    private String shopLink(Long orgId, Long ownerId, Long campusId, String source) {
        String url = shopService.shopUrl(orgId);
        StringBuilder sb = new StringBuilder(url);
        sb.append(url.contains("?") ? "&" : "?").append("src=").append(
                notBlank(source) ? source : "AI_KF");
        if (ownerId != null) {
            sb.append("&aid=").append(ownerId);
        }
        if (campusId != null) {
            sb.append("&cid=").append(campusId);
        }
        return sb.toString();
    }

    /** 频控：同会话（家长 + 客服账号）24h/7d/30d 上限 + 机构日上限；家长明确索要链接时只做 60 秒防抖 */
    private boolean linkFrequencyBlocked(Long orgId, String externalUserId, String openKfId, String lastParent,
                                         Map<String, Object> policy) {
        LocalDateTime now = LocalDateTime.now();
        long orgToday = countSentBatches(orgId, null, null, LocalDate.now().atStartOfDay());
        int dailyLimit = clampInt(policy.get("aiLinkOrgDailyLimit"), 50, 1, 200);
        if (AiLinkIntent.resendRequested(lastParent)) {
            // 家长明确说「报名链接发下 / 发我 / 再发一次」：不受单会话 24h/7d/30d 限制，60 秒内不重复发
            if (countSentBatches(orgId, externalUserId, openKfId, now.minusSeconds(60)) > 0) {
                return true;
            }
            if (orgToday >= dailyLimit) {
                log.warn("wecom ai link org daily cap reached org={} limit={}", orgId, dailyLimit);
                return true;
            }
            return false;
        }
        int cooldown = clampInt(policy.get("aiLinkCooldownHours"), 24, 1, 168);
        if (countSentBatches(orgId, externalUserId, openKfId, now.minusHours(cooldown)) > 0) {
            return true;
        }
        if (countSentBatches(orgId, externalUserId, openKfId, now.minusDays(7))
                >= clampInt(policy.get("aiLinkMaxPer7Days"), 2, 1, 5)) {
            return true;
        }
        if (countSentBatches(orgId, externalUserId, openKfId, now.minusDays(30))
                >= clampInt(policy.get("aiLinkMaxPer30Days"), 3, 1, 10)) {
            return true;
        }
        if (orgToday >= dailyLimit) {
            log.warn("wecom ai link org daily cap reached org={} limit={}", orgId, dailyLimit);
            return true;
        }
        return false;
    }

    /** 按发送批次计数：BOTH 一次发两条链接共用 sent_at，频控只算 1 次 */
    private long countSentBatches(Long orgId, String externalUserId, String openKfId, LocalDateTime since) {
        LambdaQueryWrapper<WecomAiLink> query = new LambdaQueryWrapper<WecomAiLink>()
                .select(WecomAiLink::getSentAt)
                .eq(WecomAiLink::getOrgId, orgId)
                .in(WecomAiLink::getStatus, WecomAiLink.STATUS_SENT,
                        WecomAiLink.STATUS_CLICKED, WecomAiLink.STATUS_BOOKED)
                .ge(WecomAiLink::getSentAt, since);
        if (notBlank(externalUserId)) {
            query.eq(WecomAiLink::getExternalUserId, externalUserId);
        }
        if (notBlank(openKfId)) {
            query.eq(WecomAiLink::getOpenKfId, openKfId);
        }
        List<WecomAiLink> rows = aiLinkMapper.selectList(query);
        return rows.stream().map(WecomAiLink::getSentAt).filter(Objects::nonNull).distinct().count();
    }

    /** 校区：线索校区 → 客服绑定校区 → 机构默认校区，仍为空则不发链接 */
    private Long resolveLinkCampus(Long orgId, Lead lead, WecomKf kf) {
        if (lead != null && lead.getCampusId() != null && lead.getCampusId() > 0) {
            return lead.getCampusId();
        }
        if (kf != null && kf.getCampusId() != null && kf.getCampusId() > 0) {
            return kf.getCampusId();
        }
        Long fallback = campusService.defaultCampusId(orgId);
        return fallback == null || fallback <= 0 ? null : fallback;
    }

    /** 归属：已归属线索不抢单 →（PHONE_FIRST）同手机号线索负责人 → 客服默认顾问 → 校区负责人 → 公海 */
    private Long resolveLinkOwner(Lead lead, Long campusId, Map<String, Object> policy) {
        String strategy = safeText(policy.get("aiLinkOwnerStrategy"), "LEAD_FIRST").toUpperCase();
        Object rawDefault = policy.get("aiLinkDefaultOwnerId");
        Long defaultOwner = rawDefault instanceof Number number ? number.longValue()
                : longValue(rawDefault == null ? "" : String.valueOf(rawDefault));
        Lead phoneLead = null;
        if ("PHONE_FIRST".equals(strategy) && lead != null && notBlank(lead.getPhone())) {
            phoneLead = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                    .eq(Lead::getOrgId, lead.getOrgId())
                    .eq(Lead::getPhone, lead.getPhone())
                    .eq(Lead::getDeleted, 0)
                    .isNotNull(Lead::getOwnerId)
                    .orderByDesc(Lead::getId)
                    .last("limit 1"));
        }
        Campus campus = campusId == null ? null : campusMapper.selectById(campusId);
        Long principalId = campus == null ? null : campus.getPrincipalId();
        return AiLinkOwner.resolve(lead, phoneLead, strategy, defaultOwner, principalId);
    }

    private String trialUrl(String token) {
        String base = publicBaseUrl == null ? "" : publicBaseUrl.trim();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/trial/" + token;
    }

    private String linkTitle(Long orgId, Long campusId) {
        Org org = orgMapper.selectById(orgId);
        Campus campus = campusId == null ? null : campusMapper.selectById(campusId);
        String orgName = org == null || !notBlank(org.getName()) ? "课程" : org.getName();
        String campusName = campus == null ? "" : safe(campus.getName());
        return orgName + (campusName.isBlank() ? "" : " · " + campusName) + " 免费试听课预约";
    }

    private String linkDescription(ShopService.AiTrialTarget target) {
        List<String> parts = new ArrayList<>();
        if (target != null && notBlank(target.courseName())) {
            parts.add(target.courseName());
        }
        if (target != null && notBlank(target.teacherName())) {
            parts.add(target.teacherName());
        }
        parts.add("选个方便的时间，老师电话确认");
        return String.join("｜", parts);
    }

    /** 发企微 link 消息并落 wecom_message（msg_type=link），返回是否发送成功 */
    private boolean sendLinkMessage(WecomConfig config, String token, Long orgId, String openKfId,
                                    String externalUserId, WecomConversation conversation,
                                    String title, String desc, String url, ReplyBudget budget) {
        if (qualityService.isBlocked(orgId, title + desc)) {
            log.warn("wecom ai link blocked by risk word org={} external={}", orgId, externalUserId);
            return false;
        }
        // 微信客服 link 消息必填 thumb_media_id：先上传一张临时封面素材，再发卡片；
        // 卡片发送失败时退回纯文本（仍带上真实链接），保证家长一定能收到可点击链接
        for (int attempt = 0; attempt < 2; attempt++) {
            if (budget != null && !budget.take()) {
                log.info("wecom ai link skipped, turn budget exhausted org={} external={} kf={}",
                        orgId, externalUserId, openKfId);
                return false;
            }
            try {
                String thumbMediaId = linkThumbMediaId(orgId, token);
                ObjectNode body = objectMapper.createObjectNode();
                body.put("touser", externalUserId);
                body.put("open_kfid", notBlank(openKfId) ? openKfId : config.getOpenKfId());
                body.put("msgtype", "link");
                ObjectNode link = body.putObject("link");
                link.put("title", title);
                link.put("desc", desc);
                link.put("url", url);
                link.put("thumb_media_id", thumbMediaId);
                JsonNode data = callPostRetry(token, "/kf/send_msg", body);

                WecomMessage message = new WecomMessage();
                message.setOrgId(orgId);
                message.setExternalUserId(externalUserId);
                message.setOpenKfId(openKfId);
                message.setDirection("OUT");
                message.setMsgType("link");
                message.setContent(url);
                String msgId = data.path("msgid").asText("");
                message.setMsgId(msgId.isBlank() ? "link-" + UUID.randomUUID() : msgId);
                message.setAutoReply(1);
                message.setSendTime(LocalDateTime.now());
                message.setCreatedAt(LocalDateTime.now());
                messageMapper.insert(message);
                touchConversation(orgId, externalUserId, openKfId, url, message.getSendTime(), false);
                try {
                    Thread.sleep(800);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return true;
            } catch (Exception e) {
                if (budget != null) {
                    budget.refund();
                }
                // 封面临时素材可能过期/失效，清掉缓存后重试一次
                linkThumbCache.remove(orgId);
                log.warn("wecom ai link card send failed org={} external={} attempt={}: {}",
                        orgId, externalUserId, attempt + 1, e.getMessage());
            }
        }
        log.warn("wecom ai link fallback to text org={} external={} url={}", orgId, externalUserId, url);
        String text = title + "\n" + desc + "\n" + url;
        try {
            return deliverAutoReply(config, token, orgId, openKfId, externalUserId, conversation,
                    List.of(text), false, budget);
        } catch (Exception e) {
            log.warn("wecom ai link text fallback failed org={} external={}: {}", orgId, externalUserId, e.getMessage());
            return false;
        }
    }

    /** 链接卡片封面：本地生成一张品牌色 PNG 并上传为企微临时图片素材，返回 thumb_media_id */
    private String linkThumbMediaId(Long orgId, String token) {
        ThumbCache cached = linkThumbCache.get(orgId);
        if (cached != null && cached.expireAt().isAfter(LocalDateTime.now())) {
            return cached.mediaId();
        }
        String mediaId = uploadMedia(token, "image", "qiming-link.png", "image/png", linkCoverPng());
        linkThumbCache.put(orgId, new ThumbCache(mediaId, LocalDateTime.now().plusHours(48)));
        return mediaId;
    }

    private byte[] linkCoverPng() {
        int size = 360;
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(new Color(31, 78, 63));
            g.fillRect(0, 0, size, size);
            g.setColor(new Color(47, 107, 86));
            g.fillOval(-70, -60, 240, 240);
            g.fillOval(210, 220, 220, 220);
            g.setColor(new Color(250, 247, 239));
            g.fillRoundRect(78, 92, 204, 176, 22, 22);
            g.setColor(new Color(31, 78, 63));
            g.fillRoundRect(100, 118, 160, 16, 8, 8);
            g.fillRoundRect(100, 152, 124, 14, 7, 7);
            g.fillRoundRect(100, 186, 144, 14, 7, 7);
            g.setColor(new Color(212, 160, 76));
            g.fillOval(236, 216, 28, 28);
        } finally {
            g.dispose();
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(img, "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new BizException(500, "生成链接封面失败：" + e.getMessage());
        }
    }

    /** 会话阶段与标签追加：去重追加，不覆盖 AI 记忆里的其它内容 */
    private void appendConversationStage(Long conversationId, String stage, String tag) {
        if (conversationId == null) {
            return;
        }
        WecomConversation current = conversationMapper.selectById(conversationId);
        if (current == null) {
            return;
        }
        String newStage = stage;
        if (notBlank(current.getAiStage()) && !current.getAiStage().contains(stage)) {
            newStage = current.getAiStage() + "," + stage;
        } else if (notBlank(current.getAiStage())) {
            newStage = current.getAiStage();
        }
        Set<String> tags = new LinkedHashSet<>();
        if (notBlank(current.getAiTags())) {
            Collections.addAll(tags, current.getAiTags().split(","));
        }
        if (notBlank(tag)) {
            tags.add(tag);
        }
        conversationMapper.update(null, new LambdaUpdateWrapper<WecomConversation>()
                .eq(WecomConversation::getId, conversationId)
                .set(WecomConversation::getAiStage, newStage)
                .set(WecomConversation::getAiTags, String.join(",", tags)));
    }

    /**
     * 拼装 AI 自动回复可参考的数据：客服话术 + 勾选的知识源，同时记录每类资料命中情况
     */
    private KnowledgeBuild replyKnowledge(WecomConfig config, WecomKf kf, Long orgId,
                                          String externalUserId, Map<String, Object> policy) {
        return replyKnowledge(config, kf, orgId, externalUserId, policy, null, null);
    }

    /**
     * 拼装知识源。scopeOverride / promptOverride 非 null 时优先使用，
     * 供试聊预览带上页面当前未保存的勾选与话术，保证所见即所得。
     */
    private KnowledgeBuild replyKnowledge(WecomConfig config, WecomKf kf, Long orgId,
                                          String externalUserId, Map<String, Object> policy,
                                          String scopeOverride, String promptOverride) {
        String prompt = promptOverride != null
                ? promptOverride
                : kf != null && notBlank(kf.getAiPrompt())
                ? kf.getAiPrompt() : config.getAutoReplyPrompt();
        Set<String> scope = new LinkedHashSet<>();
        // 空串代表用户明确一个知识源都不选，只有从未配置过（null）才回落到默认知识源
        String scopeText = scopeOverride != null
                ? scopeOverride
                : kf != null && kf.getAiScope() != null ? kf.getAiScope() : defaultScope();
        for (String item : scopeText.split(",")) {
            if (notBlank(item)) {
                scope.add(item.trim().toUpperCase());
            }
        }
        StringBuilder sb = new StringBuilder();
        List<Map<String, Object>> sources = new ArrayList<>();
        // 商城知识块：先算出来，COURSE 源按同名课程去重，避免同一门课出现两段不同口径
        ShopService.AiShopKnowledge shopKnowledge = flag(policy.get("includeShop"))
                ? shopService.aiKnowledge(orgId, flag(policy.get("quotePrice")),
                clampInt(policy.get("shopTopCourses"), 6, 1, 12))
                : null;
        if (notBlank(prompt)) {
            sb.append("机构补充要求：").append(prompt.trim()).append("\n");
        }
        if (scope.contains("ORG")) {
            Org org = orgMapper.selectById(orgId);
            StringBuilder part = new StringBuilder();
            if (org != null) {
                part.append("【机构信息】名称：").append(safe(org.getName()));
                if (notBlank(org.getContactName())) {
                    part.append("；联系人：").append(org.getContactName());
                }
                if (notBlank(org.getContactPhone())) {
                    part.append("；联系电话：").append(org.getContactPhone());
                }
                part.append("\n");
            }
            List<Campus> campuses = campusMapper.selectList(new LambdaQueryWrapper<Campus>()
                    .eq(Campus::getOrgId, orgId)
                    .eq(Campus::getStatus, "ACTIVE")
                    .orderByAsc(Campus::getSortNo)
                    .last("limit 8"));
            if (!campuses.isEmpty()) {
                part.append("【校区】\n");
                for (Campus campus : campuses) {
                    part.append("- ").append(campus.getName());
                    if (notBlank(campus.getAddress())) {
                        part.append("，地址：").append(campus.getAddress());
                    } else {
                        // 通知兜底：校区地址未维护时不省略地址字段，提示家长联系校区确认
                        part.append("，地址：校区地址待完善，请联系校区确认");
                    }
                    if (notBlank(campus.getPhone())) {
                        part.append("，电话：").append(campus.getPhone());
                    }
                    part.append("\n");
                }
            }
            appendSource(sb, sources, "ORG", "机构与校区", part, campuses.size() + (org == null ? 0 : 1));
        }
        if (scope.contains("COURSE")) {
            List<Course> courses = courseMapper.selectList(new LambdaQueryWrapper<Course>()
                    .eq(Course::getOrgId, orgId)
                    .eq(Course::getStatus, "ACTIVE")
                    .orderByAsc(Course::getId)
                    .last("limit 12")).stream()
                    // 同名课程只保留商城块（带价格与班期），课程体系里不再重复
                    .filter(course -> shopKnowledge == null
                            || !shopKnowledge.courseNames().contains(course.getName()))
                    .toList();
            if (!courses.isEmpty()) {
                StringBuilder part = new StringBuilder("【课程体系】\n");
                for (Course course : courses) {
                    part.append("- ").append(course.getName());
                    List<String> tags = new ArrayList<>();
                    if (notBlank(course.getCategory())) {
                        tags.add(course.getCategory());
                    }
                    if (notBlank(course.getLevel())) {
                        tags.add(course.getLevel());
                    }
                    if (notBlank(course.getAgeRange())) {
                        tags.add("适合 " + course.getAgeRange());
                    }
                    if (course.getTotalLessons() != null && course.getTotalLessons() > 0) {
                        tags.add(course.getTotalLessons() + " 课时");
                    }
                    if (!tags.isEmpty()) {
                        part.append("（").append(String.join("，", tags)).append("）");
                    }
                    if (notBlank(course.getDescription())) {
                        part.append("：").append(course.getDescription().trim());
                    }
                    part.append("\n");
                }
                appendSource(sb, sources, "COURSE", "课程体系", part, courses.size());
            }
        }
        if (scope.contains("CLASS")) {
            List<EduClass> classes = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                    .eq(EduClass::getOrgId, orgId)
                    .orderByAsc(EduClass::getId)
                    .last("limit 12"));
            if (!classes.isEmpty()) {
                StringBuilder part = new StringBuilder("【在开班级与上课时间】\n");
                for (EduClass clazz : classes) {
                    part.append("- ").append(clazz.getName());
                    if (notBlank(clazz.getCourseName())) {
                        part.append("（").append(clazz.getCourseName()).append("）");
                    }
                    if (notBlank(clazz.getScheduleText())) {
                        part.append("，上课时间：").append(clazz.getScheduleText());
                    }
                    int capacity = clazz.getCapacity() == null ? 0 : clazz.getCapacity();
                    int count = clazz.getStudentCount() == null ? 0 : clazz.getStudentCount();
                    if (capacity > 0) {
                        part.append("，剩余名额：").append(Math.max(0, capacity - count)).append(" 人");
                    }
                    part.append("\n");
                }
                appendSource(sb, sources, "CLASS", "班级与课表", part, classes.size());
            }
        }
        // 报名商城知识源：紧接班级之后注入，价格口径由 quotePrice 控制
        if (shopKnowledge != null && notBlank(shopKnowledge.text())) {
            appendSource(sb, sources, "SHOP", "报名商城", new StringBuilder(shopKnowledge.text()),
                    shopKnowledge.courseCount());
        }
        if (scope.contains("TRIAL")) {
            String trial = safeText(policy.get("trialInfo"), "");
            StringBuilder part = new StringBuilder("【试听安排】\n");
            part.append(notBlank(trial) ? trial : "可先安排一次免费试听，试听后再根据孩子情况推荐班型；"
                    + "试听需要先确认孩子年龄和方便的时间，由顾问安排具体班级。").append("\n");
            // P0 轻量试听时段：机构维护了可约时段就按真实时段回答，未维护时沿用上面的口径
            String slots = settingService.get(orgId, "trial_slots");
            if (notBlank(slots)) {
                String text = slots.trim();
                part.append("可约时段：").append(text.length() > 120 ? text.substring(0, 120) : text).append("\n");
            }
            appendSource(sb, sources, "TRIAL", "试听政策", part, 1);
        }
        if (scope.contains("GIFT")) {
            List<MktGift> gifts = giftMapper.selectList(new LambdaQueryWrapper<MktGift>()
                    .eq(MktGift::getOrgId, orgId)
                    .eq(MktGift::getStatus, "ACTIVE")
                    .orderByDesc(MktGift::getId)
                    .last("limit 8"));
            if (!gifts.isEmpty()) {
                StringBuilder part = new StringBuilder("【可赠送礼品与体验课】\n");
                for (MktGift gift : gifts) {
                    part.append("- ").append(gift.getName());
                    if (notBlank(gift.getValueText())) {
                        part.append("（").append(gift.getValueText()).append("）");
                    }
                    if (notBlank(gift.getDescription())) {
                        part.append("：").append(gift.getDescription().trim());
                    }
                    part.append("\n");
                }
                appendSource(sb, sources, "GIFT", "礼品与体验课", part, gifts.size());
            }
        }
        // 知识库与客户记忆属于基础事实，始终参考，避免旧配置丢掉关键信息
        String faq = knowledgeService.faqBlock(orgId);
        if (notBlank(faq)) {
            appendSource(sb, sources, "FAQ", "知识库问答", new StringBuilder(faq), countFaq(orgId));
        }
        // 扩展知识源：按客服配置的两个独立开关决定是否引用，默认关闭
        if (flag(policy.get("includeScripts"))) {
            String scripts = scriptService.aiReplyBlock(orgId);
            if (notBlank(scripts)) {
                appendSource(sb, sources, "SCRIPT", "销售话术库", new StringBuilder(scripts),
                        (int) scriptService.aiReplyCount(orgId));
            }
        }
        if (flag(policy.get("includePromotions"))) {
            String promotions = promotionService.aiReplyBlock(orgId);
            if (notBlank(promotions)) {
                appendSource(sb, sources, "PROMOTION", "优惠方案", new StringBuilder(promotions),
                        (int) promotionService.aiReplyCount(orgId));
            }
        }
        // P1 知识源：师资 / 报名退费政策 / 教材大纲，按 aiScope 勾选启用，默认不在基础范围里
        if (scope.contains("TEACHER")) {
            List<SysUser> teachers = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                    .eq(SysUser::getOrgId, orgId)
                    .eq(SysUser::getRole, "TEACHER")
                    .eq(SysUser::getStatus, "ACTIVE")
                    .orderByAsc(SysUser::getId)
                    .last("limit 8"));
            if (!teachers.isEmpty()) {
                StringBuilder part = new StringBuilder("【师资介绍】\n");
                for (SysUser teacher : teachers) {
                    part.append("- ").append(teacher.getName());
                    if (notBlank(teacher.getTitle())) {
                        part.append("（").append(teacher.getTitle()).append("）");
                    }
                    part.append("\n");
                }
                // 机构可补充教龄/证书/授课风格，只输出文本，不涉及课酬与排班
                String profiles = settingService.get(orgId, "teacher_profiles");
                if (notBlank(profiles)) {
                    String text = profiles.replaceAll("\\s+", " ").trim();
                    part.append("师资说明：").append(text.length() > 200 ? text.substring(0, 200) : text).append("\n");
                }
                appendSource(sb, sources, "TEACHER", "师资介绍", part, teachers.size());
            }
        }
        if (scope.contains("POLICY")) {
            Map<String, String> labels = new LinkedHashMap<>();
            labels.put("enroll_policy", "报名须知");
            labels.put("refund_policy", "退费规则");
            labels.put("leave_policy", "请假补课");
            labels.put("transfer_policy", "转班规则");
            StringBuilder part = new StringBuilder("【报名与退费政策】\n");
            int items = 0;
            for (Map.Entry<String, String> entry : labels.entrySet()) {
                String value = settingService.get(orgId, entry.getKey());
                if (notBlank(value)) {
                    String text = value.replaceAll("\\s+", " ").trim();
                    part.append("- ").append(entry.getValue()).append("：")
                            .append(text.length() > 100 ? text.substring(0, 100) : text).append("\n");
                    items++;
                }
            }
            if (items > 0) {
                appendSource(sb, sources, "POLICY", "报名与退费政策", part, items);
            }
        }
        if (scope.contains("OUTLINE")) {
            List<Material> materials = materialMapper.selectList(new LambdaQueryWrapper<Material>()
                    .eq(Material::getOrgId, orgId)
                    .eq(Material::getStatus, "READY")
                    .orderByAsc(Material::getId)
                    .last("limit 6"));
            if (!materials.isEmpty()) {
                Map<Long, String> courseNames = new LinkedHashMap<>();
                List<Long> courseIds = materials.stream().map(Material::getCourseId)
                        .filter(Objects::nonNull).distinct().toList();
                if (!courseIds.isEmpty()) {
                    courseMapper.selectBatchIds(courseIds).forEach(course ->
                            courseNames.put(course.getId(), course.getName()));
                }
                StringBuilder part = new StringBuilder("【教材与课程大纲】\n");
                for (Material material : materials) {
                    part.append("- ");
                    String courseName = courseNames.get(material.getCourseId());
                    if (notBlank(courseName)) {
                        part.append(courseName).append("：");
                    }
                    part.append(material.getName());
                    String summary = materialSummary(material.getAnalysisJson());
                    if (notBlank(summary)) {
                        part.append("（").append(summary).append("）");
                    }
                    part.append("\n");
                }
                appendSource(sb, sources, "OUTLINE", "教材与大纲", part, materials.size());
            }
        }
        {
            Student student = notBlank(externalUserId) ? studentMapper.selectOne(
                    new LambdaQueryWrapper<Student>()
                            .eq(Student::getOrgId, orgId)
                            .eq(Student::getWecomExternalUserId, externalUserId)
                            .last("limit 1")) : null;
            if (student != null) {
                // 隐私收紧：只给本会话绑定学员的班级与课时区间，不输出家长姓名、手机号与精确课时
                StringBuilder part = new StringBuilder("【在读学员档案】\n");
                part.append("- 学员：").append(student.getName());
                if (student.getClassId() != null) {
                    EduClass clazz = classMapper.selectById(student.getClassId());
                    if (clazz != null) {
                        part.append("；班级：").append(clazz.getName());
                        if (notBlank(clazz.getScheduleText())) {
                            part.append("；上课时间：").append(clazz.getScheduleText());
                        }
                    }
                }
                int total = student.getTotalLessons() == null ? 0 : student.getTotalLessons();
                int used = student.getUsedLessons() == null ? 0 : student.getUsedLessons();
                int remaining = Math.max(0, total - used);
                if (remaining <= 0) {
                    part.append("；课时已用完");
                } else {
                    // 课时改区间（5 节一档），避免截图外泄精确余额
                    part.append("；剩余约 ").append(Math.max(5, remaining / 5 * 5)).append(" 课时");
                }
                part.append("\n");
                appendSource(sb, sources, "STUDENT", "学员档案", part, 1);
            }
        }
        {
            WecomConversation conversation = findConversation(orgId, externalUserId, null);
            if (conversation != null && notBlank(conversation.getAiSummary())) {
                StringBuilder part = new StringBuilder("【历史沟通记忆】\n");
                part.append("- 阶段：").append(safeText(conversation.getAiStage(), "未判断")).append("\n");
                part.append("- 标签：").append(safeText(conversation.getAiTags(), "无")).append("\n");
                part.append("- 要点：").append(conversation.getAiSummary()).append("\n");
                if (notBlank(conversation.getAiNextAction())) {
                    part.append("- 建议下一步：").append(conversation.getAiNextAction()).append("\n");
                }
                appendSource(sb, sources, "MEMORY", "对话记忆", part, 1);
            }
        }
        if (sb.isEmpty()) {
            return new KnowledgeBuild(null, sources);
        }
        // 报名链接由系统卡片下发：模型只负责自然承接，不承诺也不解释链接发送，避免频控拦截时出现空头承诺
        if (flag(policy.get("aiLinkEnabled"))) {
            sb.append("家长索要报名或试听链接时自然承接并继续了解孩子情况即可；")
                    .append("真实链接由系统按策略自动附上，不要编造网址，也不要说没有链接；")
                    .append("不要在回复里承诺「马上发/稍后发」。");
        }
        // 收尾改为条件式：开启价格口径时允许引用商城价格与优惠，否则一律不外发金额
        if (flag(policy.get("quotePrice"))) {
            sb.append("以上资料中的价格与优惠可直接引用，但不得承诺额外折扣；")
                    .append("未提供的信息不要编造；涉及退费、投诉、孩子具体情况时先安抚，再转人工。");
        } else {
            sb.append("以上资料中的金额一律不外发，只说费用与课时、班型有关；")
                    .append("未提供的信息不要编造；涉及退费、投诉、孩子具体情况时先安抚，再转人工。");
        }
        return new KnowledgeBuild(sb.toString(), sources);
    }

    /** 教材大纲只取 AI 分析结果里的摘要，不把全文塞进提示词，避免版权与超长注入 */
    private String materialSummary(String analysisJson) {
        if (!notBlank(analysisJson)) {
            return "";
        }
        try {
            JsonNode root = objectMapper.readTree(analysisJson);
            String summary = root.path("summary").asText("");
            if (notBlank(summary)) {
                String text = summary.replaceAll("\\s+", " ").trim();
                return text.length() > 60 ? text.substring(0, 60) : text;
            }
        } catch (Exception e) {
            log.debug("material analysis parse skipped: {}", e.getMessage());
        }
        return "";
    }

    private void appendSource(StringBuilder sb, List<Map<String, Object>> sources, String key,
                              String label, StringBuilder part, int items) {
        if (part == null || part.isEmpty()) {
            return;
        }
        sb.append(part);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("key", key);
        row.put("label", label);
        row.put("items", items);
        row.put("chars", part.length());
        String text = part.toString().replace("\n", " ").trim();
        row.put("preview", text.length() > 90 ? text.substring(0, 90) + "…" : text);
        sources.add(row);
    }

    private int countFaq(Long orgId) {
        Long count = knowledgeService.list(orgId, null, null).stream()
                .filter(item -> item.getEnabled() != null && item.getEnabled() == 1).count();
        return count.intValue();
    }

    private record KnowledgeBuild(String text, List<Map<String, Object>> sources) {
    }

    private String defaultScope() {
        return "ORG,COURSE,CLASS,TRIAL,GIFT,FAQ,STUDENT,MEMORY";
    }

    /**
     * 读取客服的 AI 接待策略（JSON 配置 + 默认值）
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> aiPolicy(WecomKf kf) {
        Map<String, Object> policy = new LinkedHashMap<>();
        policy.put("tone", "WARM");
        policy.put("persona", "课程顾问老师");
        policy.put("maxChars", 90);
        policy.put("segments", 1);
        policy.put("useEmoji", true);
        policy.put("askBack", true);
        policy.put("quotePrice", false);
        policy.put("activeHours", "");
        policy.put("offHoursReply", "");
        policy.put("handoffReply", "收到，我请人工老师马上为您跟进，请稍等～");
        policy.put("handoffKeywords", List.of("人工", "转老师", "投诉", "退费", "退钱"));
        policy.put("blockedTopics", List.of("承诺提分", "保证效果", "透露其他学员信息"));
        policy.put("signature", "");
        policy.put("trialInfo", "");
        // 扩展知识源：销售话术库 / 优惠方案 / 报名商城，默认关闭，不改变既有回复行为
        policy.put("includeScripts", false);
        policy.put("includePromotions", false);
        policy.put("includeShop", false);
        policy.put("shopTopCourses", 6);
        // 自助报名链接：默认关闭，开启后才在意向命中时发链接
        policy.put("aiLinkEnabled", false);
        policy.put("aiLinkType", "TRIAL");
        policy.put("aiLinkExpireDays", 7);
        policy.put("aiLinkMaxUses", 3);
        policy.put("aiLinkCooldownHours", 24);
        policy.put("aiLinkMaxPer7Days", 2);
        policy.put("aiLinkMaxPer30Days", 3);
        policy.put("aiLinkOrgDailyLimit", 50);
        policy.put("aiLinkIntentScore", 70);
        policy.put("aiLinkOwnerStrategy", "LEAD_FIRST");
        policy.put("aiLinkDefaultOwnerId", null);
        policy.put("aiLinkTodo", true);
        policy.put("aiLinkPrefix", "我把试听预约链接发您，选个方便的时间就行～");
        policy.put("aiLinkAfterSendHandoff", false);
        policy.put("welcomeMessage", "");
        if (kf != null && notBlank(kf.getAiConfigJson())) {
            try {
                Map<String, Object> saved = objectMapper.readValue(kf.getAiConfigJson(), Map.class);
                if (saved != null) {
                    policy.putAll(saved);
                }
            } catch (Exception e) {
                log.warn("parse wecom ai config failed: {}", e.getMessage());
            }
        }
        policy.put("welcomeMessage",
                sanitizeWelcomeMessage(Objects.toString(policy.get("welcomeMessage"), "")));
        return policy;
    }

    /**
     * 保存前的配置夹紧：数值越界按范围截断，枚举非法回落默认，开关统一成布尔。
     * 只处理新增的商城与链接字段，其余字段原样保留。
     */
    private Map<String, Object> normalizeAiConfig(Map<String, Object> raw) {
        Map<String, Object> config = new LinkedHashMap<>(raw == null ? Map.of() : raw);
        config.put("includeShop", flag(config.get("includeShop")));
        config.put("shopTopCourses", clampInt(config.get("shopTopCourses"), 6, 1, 12));
        config.put("aiLinkEnabled", flag(config.get("aiLinkEnabled")));
        config.put("aiLinkTodo", config.get("aiLinkTodo") == null || flag(config.get("aiLinkTodo")));
        config.put("aiLinkAfterSendHandoff", flag(config.get("aiLinkAfterSendHandoff")));
        config.put("aiLinkExpireDays", clampInt(config.get("aiLinkExpireDays"), 7, 1, 30));
        config.put("aiLinkMaxUses", clampInt(config.get("aiLinkMaxUses"), 3, 1, 5));
        config.put("aiLinkCooldownHours", clampInt(config.get("aiLinkCooldownHours"), 24, 1, 168));
        int maxPer7 = clampInt(config.get("aiLinkMaxPer7Days"), 2, 1, 5);
        int maxPer30 = clampInt(config.get("aiLinkMaxPer30Days"), 3, 1, 10);
        if (maxPer7 > maxPer30) {
            maxPer7 = maxPer30;
        }
        config.put("aiLinkMaxPer7Days", maxPer7);
        config.put("aiLinkMaxPer30Days", maxPer30);
        config.put("aiLinkOrgDailyLimit", clampInt(config.get("aiLinkOrgDailyLimit"), 50, 1, 200));
        config.put("aiLinkIntentScore", clampInt(config.get("aiLinkIntentScore"), 70, 50, 95));
        String type = safeText(config.get("aiLinkType"), "TRIAL").toUpperCase();
        config.put("aiLinkType", List.of("TRIAL", "SHOP", "BOTH").contains(type) ? type : "TRIAL");
        String strategy = safeText(config.get("aiLinkOwnerStrategy"), "LEAD_FIRST").toUpperCase();
        config.put("aiLinkOwnerStrategy",
                List.of("LEAD_FIRST", "PHONE_FIRST", "KF_DEFAULT", "CAMPUS_PRINCIPAL").contains(strategy)
                        ? strategy : "LEAD_FIRST");
        Object owner = config.get("aiLinkDefaultOwnerId");
        String ownerText = owner == null ? "" : String.valueOf(owner).trim();
        if (ownerText.isEmpty() || "null".equalsIgnoreCase(ownerText)) {
            config.put("aiLinkDefaultOwnerId", null);
        } else {
            Long ownerId = longValue(ownerText);
            if (ownerId == null || ownerId <= 0) {
                // 以前会静默清空，导致保存后归属顾问悄悄丢失；这里明确拒绝，让调用方纠正
                throw new BizException("默认归属顾问格式不正确，请从成员列表重新选择");
            }
            config.put("aiLinkDefaultOwnerId", ownerId);
        }
        String prefix = safeText(config.get("aiLinkPrefix"), "我把试听预约链接发您，选个方便的时间就行～");
        config.put("aiLinkPrefix", prefix.length() > 60 ? prefix.substring(0, 60) : prefix);
        String welcome = sanitizeWelcomeMessage(Objects.toString(config.get("welcomeMessage"), ""));
        config.put("welcomeMessage", welcome.length() > 500 ? welcome.substring(0, 500) : welcome);
        return config;
    }

    private int clampInt(Object value, int fallback, int min, int max) {
        int parsed = fallback;
        if (value instanceof Number number) {
            parsed = number.intValue();
        } else if (value != null && notBlank(String.valueOf(value))) {
            try {
                parsed = Integer.parseInt(String.valueOf(value).trim());
            } catch (Exception e) {
                parsed = fallback;
            }
        }
        return Math.max(min, Math.min(max, parsed));
    }

    private Long longValue(String value) {
        try {
            long parsed = Long.parseLong(value.trim());
            return parsed > 0 ? parsed : null;
        } catch (Exception e) {
            return null;
        }
    }

    private List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().filter(Objects::nonNull).map(String::valueOf)
                    .map(String::trim).filter(v -> !v.isBlank()).toList();
        }
        if (value == null) {
            return List.of();
        }
        String text = String.valueOf(value);
        List<String> result = new ArrayList<>();
        for (String item : text.split("[,，、\\s]+")) {
            if (!item.isBlank()) {
                result.add(item.trim());
            }
        }
        return result;
    }

    private boolean hitKeyword(String text, List<String> keywords) {
        if (!notBlank(text) || keywords == null || keywords.isEmpty()) {
            return false;
        }
        for (String keyword : keywords) {
            if (notBlank(keyword) && text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private boolean inServiceHours(String hours) {
        try {
            String[] range = hours.split("[-~—]");
            if (range.length != 2) {
                return true;
            }
            java.time.LocalTime start = java.time.LocalTime.parse(range[0].trim());
            java.time.LocalTime end = java.time.LocalTime.parse(range[1].trim());
            java.time.LocalTime now = java.time.LocalTime.now();
            if (end.isAfter(start)) {
                return !now.isBefore(start) && !now.isAfter(end);
            }
            return !now.isBefore(start) || !now.isAfter(end);
        } catch (Exception e) {
            return true;
        }
    }

    private String safeText(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? fallback : text;
    }

    /**
     * 自有聊天界面底部 AI 建议回复：生成 2~3 条供客服修改后发送；
     * 仅在本平台 PC / 移动 H5 界面展示，企业微信 / 个人微信客户端内不提供此入口。
     */
    public Map<String, Object> aiSuggestions(Long orgId, String externalUserId, String openKfId) {
        WecomConfig config = config(orgId);
        Map<String, Object> result = new LinkedHashMap<>();
        if (config == null || (config.getAiSuggest() != null && config.getAiSuggest() == 0)) {
            result.put("enabled", false);
            result.put("suggestions", List.of());
            result.put("scope", "OWN_CHAT_ONLY");
            result.put("message", "AI 建议回复已关闭");
            return result;
        }
        if (!notBlank(externalUserId)) {
            throw new BizException("缺少客户标识");
        }
        String kfId = openKfId == null ? "" : openKfId.trim();
        WecomConversation conversation = findConversation(orgId, externalUserId, kfId);
        if (!notBlank(kfId) && conversation != null) {
            kfId = safe(conversation.getOpenKfId());
        }
        if (conversation == null) {
            conversation = findConversation(orgId, externalUserId, kfId);
        }
        WecomKf kf = notBlank(kfId) ? kfMapper.selectOne(new LambdaQueryWrapper<WecomKf>()
                .eq(WecomKf::getOrgId, orgId).eq(WecomKf::getOpenKfId, kfId).last("limit 1")) : null;
        List<WecomMessage> history = messages(orgId, externalUserId, kfId);
        if (history.size() > 20) {
            history = history.subList(history.size() - 20, history.size());
        }
        List<String> lines = history.stream()
                .map(m -> ("IN".equals(m.getDirection()) ? "家长：" : "机构：") + safe(m.getContent()))
                .toList();
        String name = conversation != null && notBlank(conversation.getNickname())
                ? conversation.getNickname() : externalUserId;
        Map<String, Object> policy = aiPolicy(kf);
        KnowledgeBuild knowledge = replyKnowledge(config, kf, orgId, externalUserId, policy);
        List<String> suggestions = aiService.wecomSuggestedReplies(name, lines, knowledge.text(), policy);
        // 建议回复同样过风险词，命中拦截的候选直接不展示；不足 2 条时补安全兜底
        List<String> safeList = suggestions.stream()
                .filter(s -> notBlank(s) && !qualityService.isBlocked(orgId, s))
                .distinct()
                .limit(3)
                .toList();
        if (safeList.size() < 2) {
            LinkedHashSet<String> merged = new LinkedHashSet<>(safeList);
            merged.add("您好，您方便说下孩子今年多大吗？我帮您推荐合适的班型～");
            merged.add("咱们可以先约一节免费试听，您看这周哪天方便带孩子过来？");
            safeList = merged.stream().limit(3).toList();
        }
        result.put("enabled", true);
        result.put("suggestions", safeList);
        result.put("scope", "OWN_CHAT_ONLY");
        result.put("message", "AI 建议仅供参考，仅在本平台聊天界面展示；企业微信 / 个人微信客户端内没有该入口，请修改后再发送");
        return result;
    }

    /**
     * 试聊预览：不真正发消息，返回 AI 会怎么回、参考了哪些知识
     */
    public Map<String, Object> previewAi(Long orgId, Map<String, Object> body) {
        String question = Objects.toString(body.get("question"), "").trim();
        if (question.isEmpty()) {
            throw new BizException("请输入家长可能会问的问题");
        }
        String openKfId = Objects.toString(body.get("openKfId"), "").trim();
        String externalUserId = Objects.toString(body.get("externalUserId"), "").trim();
        WecomKf kf = notBlank(openKfId)
                ? kfMapper.selectOne(new LambdaQueryWrapper<WecomKf>()
                .eq(WecomKf::getOrgId, orgId).eq(WecomKf::getOpenKfId, openKfId).last("limit 1"))
                : kfMapper.selectOne(new LambdaQueryWrapper<WecomKf>()
                .eq(WecomKf::getOrgId, orgId).orderByAsc(WecomKf::getId).last("limit 1"));
        WecomConfig config = config(orgId);
        if (config == null) {
            throw new BizException("请先完成企微对接配置");
        }
        Map<String, Object> policy = aiPolicy(kf);
        // 试聊按页面当前表单实时生效：未保存的开关、链接类型、话术都要参与本次预览
        Object rawConfig = body.get("aiConfig");
        if (rawConfig instanceof Map<?, ?> configMap && !configMap.isEmpty()) {
            Map<String, Object> merged = new LinkedHashMap<>(policy);
            configMap.forEach((key, value) -> merged.put(String.valueOf(key), value));
            policy = previewPolicy(merged);
        }
        Object scopeRaw = body.get("aiScope");
        String scopeOverride = scopeRaw == null ? null : Objects.toString(scopeRaw, "");
        Object promptRaw = body.get("aiPrompt");
        String promptOverride = promptRaw == null ? null : Objects.toString(promptRaw, "");
        List<String> lines = new ArrayList<>();
        List<String> recentParents = new ArrayList<>();
        // 试聊窗口是多轮模拟：优先使用前端传来的对话上下文，保证连续追问也连贯
        Object historyRaw = body.get("history");
        if (historyRaw instanceof List<?> list && !list.isEmpty()) {
            int start = Math.max(0, list.size() - 20);
            for (Object item : list.subList(start, list.size())) {
                if (!(item instanceof Map<?, ?> row)) {
                    continue;
                }
                String content = Objects.toString(row.get("text"), "").trim();
                if (content.isEmpty()) {
                    continue;
                }
                if (content.length() > 500) {
                    content = content.substring(0, 500);
                }
                String role = Objects.toString(row.get("role"), "parent");
                boolean parent = !("ai".equals(role) || "org".equals(role) || "link".equals(role));
                if (parent) {
                    recentParents.add(content);
                }
                lines.add((parent ? "家长：" : "机构：") + content);
            }
        } else if (notBlank(externalUserId)) {
            List<WecomMessage> history = messages(orgId, externalUserId, openKfId);
            lines.addAll(history.stream().skip(Math.max(0, history.size() - 12))
                    .map(m -> ("IN".equals(m.getDirection()) ? "家长：" : "机构：") + m.getContent())
                    .toList());
            recentParents.addAll(recentParentMessages(history));
        }
        lines.add("家长：" + question);
        recentParents.add(question);
        if (recentParents.size() > 6) {
            recentParents = new ArrayList<>(recentParents.subList(recentParents.size() - 6, recentParents.size()));
        }

        long start = System.currentTimeMillis();
        KnowledgeBuild knowledge = replyKnowledge(config, kf, orgId, externalUserId, policy,
                scopeOverride, promptOverride);
        com.qiming.ai.ai.AiService.WecomReply generated = aiService.wecomReplyMessages(
                notBlank(externalUserId) ? externalUserId : "家长", lines, knowledge.text(), policy);
        List<String> replies = generated == null ? List.of() : generated.messages();
        long cost = System.currentTimeMillis() - start;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("messages", replies);
        result.put("sources", knowledge.sources());
        result.put("chars", knowledge.text() == null ? 0 : knowledge.text().length());
        result.put("ms", cost);
        result.put("tone", policy.get("tone"));
        result.put("segments", policy.get("segments"));
        result.put("maxChars", policy.get("maxChars"));
        result.put("intent", generated == null ? "OTHER" : generated.intent());
        result.put("intentScore", generated == null ? 0 : generated.intentScore());
        // 开关已开但机构没有可用资料时给出明确提示，避免配置页误以为已经生效
        List<String> warnings = new ArrayList<>();
        if (flag(policy.get("includeScripts")) && scriptService.aiReplyCount(orgId) == 0) {
            warnings.add("已开启销售话术库，但当前机构没有启用的销售话术");
        }
        if (flag(policy.get("includePromotions")) && promotionService.aiReplyCount(orgId) == 0) {
            warnings.add("已开启优惠方案，但当前机构没有审批通过且在有效期内的优惠方案");
        }
        boolean shopHasCourse = false;
        int shopCourseCount = 0;
        if (flag(policy.get("includeShop"))) {
            shopCourseCount = shopService.aiKnowledge(orgId, flag(policy.get("quotePrice")),
                    clampInt(policy.get("shopTopCourses"), 6, 1, 12)).courseCount();
            shopHasCourse = shopCourseCount > 0;
            if (!shopHasCourse) {
                warnings.add("已开启商城知识源，但本机构没有可报班级（全部满班/未上架）");
            }
            if (!flag(policy.get("quotePrice"))) {
                warnings.add("已开启商城知识源，但价格口径未开放，家长问价时只会给区间说明");
            }
        }
        List<Map<String, Object>> links = new ArrayList<>();
        if (flag(policy.get("aiLinkEnabled"))) {
            List<String> linkKinds = AiLinkIntent.linkKinds(safeText(policy.get("aiLinkType"), "TRIAL"));
            if (linkKinds.contains(WecomAiLink.KIND_TRIAL) && shopService.aiTrialTarget(orgId) == null) {
                warnings.add("已开启报名链接，但本机构没有可试听班级（全部满班/未上架）");
            }
            if (linkKinds.contains(WecomAiLink.KIND_SHOP)
                    && shopService.aiKnowledge(orgId, false,
                    clampInt(policy.get("shopTopCourses"), 6, 1, 12)).courseCount() == 0) {
                warnings.add("已开启报名链接，但本机构没有可报课程（全部满班/未上架）");
            }
            Object rawOwner = policy.get("aiLinkDefaultOwnerId");
            boolean hasOwner = rawOwner != null && notBlank(String.valueOf(rawOwner));
            boolean campusHasPrincipal = false;
            Long defaultCampus = campusService.defaultCampusId(orgId);
            if (defaultCampus != null && defaultCampus > 0) {
                Campus campus = campusMapper.selectById(defaultCampus);
                campusHasPrincipal = campus != null && campus.getPrincipalId() != null;
            }
            if (!hasOwner && !campusHasPrincipal) {
                warnings.add("已开启报名链接，但未配置默认归属顾问，新家长将进入公海");
            }
            // 与真实链路同一套触发判定：抑制词一票否决，模型意向达阈值或关键词窗口命中
            int threshold = clampInt(policy.get("aiLinkIntentScore"), 70, 50, 95);
            boolean triggered = AiLinkIntent.triggered(recentParents,
                    generated == null ? null : generated.intent(),
                    generated == null ? 0 : generated.intentScore(), threshold);
            if (triggered) {
                Lead lead = notBlank(externalUserId) ? leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                        .eq(Lead::getOrgId, orgId)
                        .eq(Lead::getExternalUserId, externalUserId)
                        .eq(Lead::getDeleted, 0)
                        .orderByDesc(Lead::getId)
                        .last("limit 1")) : null;
                boolean linkable = lead == null
                        || (!"SIGNED".equals(lead.getStage()) && !"LOST".equals(lead.getStage()));
                if (linkable && lead != null && notBlank(lead.getPhone())) {
                    long active = studentMapper.selectCount(new LambdaQueryWrapper<Student>()
                            .eq(Student::getOrgId, orgId)
                            .eq(Student::getParentPhone, lead.getPhone())
                            .eq(Student::getStatus, "ACTIVE"));
                    linkable = active == 0;
                }
                if (linkable) {
                    AiLinkPlan plan = resolveAiLinkPlan(orgId, kf, lead, policy);
                    if (plan == null) {
                        warnings.add("已开启报名链接，但当前没有可用校区或可发资源，试聊暂不生成链接");
                    } else {
                        try {
                            links.addAll(buildPreviewLinks(orgId, plan));
                        } catch (Exception e) {
                            log.warn("wecom ai preview link failed org={}: {}", orgId, e.getMessage());
                            warnings.add("试聊预览链接生成失败，请稍后重试");
                        }
                    }
                }
            }
        }
        result.put("links", links);
        result.put("warnings", warnings);
        return result;
    }

    /**
     * 试聊预览用表单配置覆盖已保存策略：数值按正式保存同一套规则夹紧，
     * 非法归属顾问回退为公海，避免因为一个临时表单值让整次预览失败。
     */
    private Map<String, Object> previewPolicy(Map<String, Object> raw) {
        Map<String, Object> copy = new LinkedHashMap<>(raw);
        Object owner = copy.get("aiLinkDefaultOwnerId");
        String ownerText = owner == null ? "" : String.valueOf(owner).trim();
        if (!ownerText.isEmpty() && !"null".equalsIgnoreCase(ownerText) && longValue(ownerText) == null) {
            copy.put("aiLinkDefaultOwnerId", null);
        }
        try {
            return normalizeAiConfig(copy);
        } catch (Exception e) {
            return copy;
        }
    }

    /**
     * 试聊预览链接：真实可打开，但来源标记为 AI_PREVIEW，2 小时有效、仅 1 次；
     * 不写 wecom_ai_link、不发消息、不建待办、不占频控，避免污染真实发送数据。
     */
    private List<Map<String, Object>> buildPreviewLinks(Long orgId, AiLinkPlan plan) {
        List<Map<String, Object>> links = new ArrayList<>();
        for (String kind : plan.kinds()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("kind", kind);
            row.put("source", TrialInviteService.SOURCE_AI_PREVIEW);
            row.put("note", "试聊预览链接：2 小时内有效、仅可使用 1 次，不占用真实发送频控");
            if (WecomAiLink.KIND_SHOP.equals(kind)) {
                row.put("url", shopLink(orgId, plan.ownerId(), plan.campusId(),
                        TrialInviteService.SOURCE_AI_PREVIEW));
                row.put("title", shopLinkTitle(orgId, plan.campusId()));
                row.put("desc", "查看课程与班次，在线提交报名");
            } else {
                TrialInvite invite = trialInviteService.createPreviewInvite(orgId, plan.campusId(),
                        plan.ownerId(), plan.target().courseId(), plan.target().teacherId());
                row.put("token", invite.getToken());
                row.put("url", trialUrl(invite.getToken()));
                row.put("title", linkTitle(orgId, plan.campusId()));
                row.put("desc", linkDescription(plan.target()));
                row.put("expireAt", invite.getExpireAt());
            }
            links.add(row);
        }
        return links;
    }

    /**
     * 知识源可用数量：给配置页展示「当前能喂给 AI 多少真实资料」
     */
    public Map<String, Object> aiSourceStats(Long orgId) {
        Map<String, Object> stats = new LinkedHashMap<>();
        Org org = orgMapper.selectById(orgId);
        long campuses = campusMapper.selectCount(new LambdaQueryWrapper<Campus>()
                .eq(Campus::getOrgId, orgId).eq(Campus::getStatus, "ACTIVE"));
        stats.put("ORG", sourceStat("机构与校区", (org == null ? 0 : 1) + campuses,
                "机构名称、联系方式、各校区地址与电话"));
        long courses = courseMapper.selectCount(new LambdaQueryWrapper<Course>()
                .eq(Course::getOrgId, orgId).eq(Course::getStatus, "ACTIVE"));
        stats.put("COURSE", sourceStat("课程体系", courses, "课程名称、级别、适龄、课时与介绍"));
        long classes = classMapper.selectCount(new LambdaQueryWrapper<EduClass>()
                .eq(EduClass::getOrgId, orgId));
        stats.put("CLASS", sourceStat("班级与课表", classes, "在开班级、上课时间、剩余名额"));
        stats.put("TRIAL", sourceStat("试听政策", 1, "试听流程与邀约口径，可在策略里自定义"));
        long gifts = giftMapper.selectCount(new LambdaQueryWrapper<MktGift>()
                .eq(MktGift::getOrgId, orgId).eq(MktGift::getStatus, "ACTIVE"));
        stats.put("GIFT", sourceStat("礼品与体验课", gifts, "可送礼品、体验课与领取说明"));
        int faq = countFaq(orgId);
        stats.put("FAQ", sourceStat("知识库问答", faq, "机构知识库里启用的标准问答"));
        long scripts = scriptService.aiReplyCount(orgId);
        stats.put("SCRIPT", sourceStat("销售话术库", scripts, "本机构启用的销售话术，按场景与使用热度引用"));
        long promotions = promotionService.aiReplyCount(orgId);
        stats.put("PROMOTION", sourceStat("优惠方案", promotions, "审批通过且在有效期内的优惠：名称、优惠内容与有效期"));
        long shopCourses = shopService.aiKnowledge(orgId, false, 12).courseCount();
        stats.put("SHOP", sourceStat("报名商城", shopCourses,
                "已上架课程与可报班级：名称、适龄、课时、价格、上课时间、余位"));
        long teachers = userMapper.selectCount(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getRole, "TEACHER")
                .eq(SysUser::getStatus, "ACTIVE"));
        stats.put("TEACHER", sourceStat("师资介绍", teachers, "在职教师姓名、职称与机构补充的师资说明"));
        long policies = 0;
        for (String key : List.of("enroll_policy", "refund_policy", "leave_policy", "transfer_policy")) {
            if (notBlank(settingService.get(orgId, key))) {
                policies++;
            }
        }
        stats.put("POLICY", sourceStat("报名与退费政策", policies,
                "机构维护的报名须知、退费、请假补课与转班规则"));
        long outlines = materialMapper.selectCount(new LambdaQueryWrapper<Material>()
                .eq(Material::getOrgId, orgId)
                .eq(Material::getStatus, "READY"));
        stats.put("OUTLINE", sourceStat("教材与大纲", outlines, "课程教材名称与 AI 识别出的单元摘要"));
        long students = studentMapper.selectCount(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, orgId)
                .isNotNull(Student::getWecomExternalUserId)
                .ne(Student::getWecomExternalUserId, ""));
        stats.put("STUDENT", sourceStat("学员档案", students,
                "已绑定微信的学员：班级、剩余课时、有效期"));
        long memories = conversationMapper.selectCount(new LambdaQueryWrapper<WecomConversation>()
                .eq(WecomConversation::getOrgId, orgId)
                .isNotNull(WecomConversation::getAiSummary)
                .ne(WecomConversation::getAiSummary, ""));
        stats.put("MEMORY", sourceStat("对话记忆", memories, "AI 自动沉淀的阶段、标签与沟通要点"));
        return stats;
    }

    private Map<String, Object> sourceStat(String label, long count, String desc) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("label", label);
        row.put("count", count);
        row.put("desc", desc);
        return row;
    }

    /**
     * AI 客户记忆：把整段对话压缩成阶段、标签与下一步动作
     */
    public Map<String, Object> refreshMemory(Long orgId, String externalUserId, String openKfId) {
        if (!notBlank(externalUserId)) {
            throw new BizException("请选择会话");
        }
        WecomConversation conversation = findConversation(orgId, externalUserId, openKfId);
        if (conversation == null) {
            throw new BizException("会话不存在");
        }
        WecomKf kf = notBlank(conversation.getOpenKfId()) ? kfMapper.selectOne(
                new LambdaQueryWrapper<WecomKf>().eq(WecomKf::getOrgId, orgId)
                        .eq(WecomKf::getOpenKfId, conversation.getOpenKfId()).last("limit 1")) : null;
        Map<String, Object> policy = aiPolicy(kf);
        List<WecomMessage> history = messages(orgId, externalUserId, conversation.getOpenKfId());
        List<String> lines = history.stream()
                .map(m -> ("IN".equals(m.getDirection()) ? "家长：" : "机构：") + m.getContent())
                .toList();
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("summary", "家长正在了解课程，尚未明确报名意向。");
        fallback.put("tags", List.of("待跟进"));
        fallback.put("stage", "了解中");
        fallback.put("nextAction", "确认孩子年龄与方便试听的时间。");
        Map<String, Object> memory = aiService.wecomConversationMemory(
                notBlank(conversation.getNickname()) ? conversation.getNickname() : externalUserId,
                lines, fallback, safeText(policy.get("persona"), "课程顾问"));
        conversation.setAiSummary(safeText(memory.get("summary"), ""));
        conversation.setAiTags(textOfList(memory.get("tags")));
        conversation.setAiStage(safeText(memory.get("stage"), ""));
        conversation.setAiNextAction(safeText(memory.get("nextAction"), ""));
        conversation.setAiMemoryAt(LocalDateTime.now());
        conversationMapper.updateById(conversation);
        return memoryView(conversation);
    }

    public Map<String, Object> memoryView(WecomConversation conversation) {
        Map<String, Object> view = new LinkedHashMap<>();
        if (conversation == null) {
            view.put("summary", "");
            view.put("tags", "");
            view.put("stage", "");
            view.put("nextAction", "");
            view.put("memoryAt", null);
            return view;
        }
        view.put("summary", safe(conversation.getAiSummary()));
        view.put("tags", safe(conversation.getAiTags()));
        view.put("stage", safe(conversation.getAiStage()));
        view.put("nextAction", safe(conversation.getAiNextAction()));
        view.put("memoryAt", conversation.getAiMemoryAt());
        return view;
    }

    private void maybeRefreshMemory(WecomConversation conversation, Long orgId,
                                    String externalUserId, String openKfId) {
        try {
            if (conversation.getAiMemoryAt() != null
                    && conversation.getAiMemoryAt().isAfter(LocalDateTime.now().minusHours(12))) {
                return;
            }
            long inbound = messageMapper.selectCount(new LambdaQueryWrapper<WecomMessage>()
                    .eq(WecomMessage::getOrgId, orgId)
                    .eq(WecomMessage::getExternalUserId, externalUserId)
                    .eq(WecomMessage::getDirection, "IN"));
            if (inbound < 4) {
                return;
            }
            refreshMemory(orgId, externalUserId, openKfId);
        } catch (Exception e) {
            log.info("wecom memory refresh skipped: {}", e.getMessage());
        }
    }

    private String textOfList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().filter(Objects::nonNull).map(String::valueOf)
                    .map(String::trim).filter(v -> !v.isBlank())
                    .collect(Collectors.joining(","));
        }
        return value == null ? "" : String.valueOf(value).trim();
    }

    private int nvl(Integer value) {
        return value == null ? 0 : value;
    }

    private boolean isForbidden(BizException e) {
        String message = e.getMessage() == null ? "" : e.getMessage();
        return message.contains("48002") || message.contains("没有调用微信客服接口的权限");
    }

    private String kfName(Long orgId, String openKfId) {
        WecomKf kf = kfMapper.selectOne(new LambdaQueryWrapper<WecomKf>()
                .eq(WecomKf::getOrgId, orgId)
                .eq(WecomKf::getOpenKfId, openKfId).last("limit 1"));
        return kf == null || !notBlank(kf.getName()) ? openKfId : kf.getName();
    }

    @Transactional
    public WecomMessage send(Long orgId, String externalUserId, String content, String openKfId) {
        if (!notBlank(externalUserId) || !notBlank(content)) {
            throw new BizException("请选择会话并输入内容");
        }
        // 人工发送前拦截违规表述，保证发出去的每一条都合规；被拦截时生成人工跟进待办
        try {
            qualityService.blockIfRisky(orgId, content);
        } catch (BizException e) {
            recordBlockedManualSend(orgId, externalUserId, openKfId, content);
            throw e;
        }
        WecomConfig config = requireChatConfig(orgId);
        String token = accessToken(config);
        WecomConversation conversation = findConversation(orgId, externalUserId, openKfId);
        String kfId = notBlank(openKfId) ? openKfId
                : (conversation != null && notBlank(conversation.getOpenKfId())
                ? conversation.getOpenKfId() : config.getOpenKfId());
        if (notBlank(kfId) && !kfId.equals(openKfId)) {
            conversation = findConversation(orgId, externalUserId, kfId);
        }
        assertConversationSendable(orgId, conversation, externalUserId, kfId);

        // 同一会话发送串行化，保证人工消息与自动回复不交叉、顺序不乱
        Object lock = conversationLock(orgId, kfId, externalUserId);
        synchronized (lock) {
            // 独立版：坐席直接回复待认领 / 已结束会话时自动认领，避免会话一直挂在待认领
            if (conversation != null) {
                claimOnManualReply(orgId, conversation);
            }
            ObjectNode body = objectMapper.createObjectNode();
            body.put("touser", externalUserId);
            body.put("open_kfid", kfId);
            body.put("msgtype", "text");
            body.putObject("text").put("content", content);

            JsonNode data = callPostRetry(token, "/kf/send_msg", body);
            String msgId = data.path("msgid").asText("");
            WecomMessage message = new WecomMessage();
            message.setOrgId(orgId);
            message.setExternalUserId(externalUserId);
            message.setOpenKfId(kfId);
            message.setDirection("OUT");
            message.setMsgType("text");
            message.setContent(content);
            message.setMsgId(msgId.isBlank() ? "out-" + UUID.randomUUID() : msgId);
            message.setAutoReply(0);
            message.setSendTime(LocalDateTime.now());
            message.setCreatedAt(LocalDateTime.now());
            messageMapper.insert(message);
            touchConversation(orgId, externalUserId, kfId, content, message.getSendTime(), false);
            return message;
        }
    }

    /** 发送前守卫：历史主体会话禁止发送；超过 48 小时可回复窗口禁止发送 */
    private void assertConversationSendable(Long orgId, WecomConversation conversation,
                                             String externalUserId, String openKfId) {
        String currentCorp = currentCorpId(orgId);
        if (conversation != null && notBlank(currentCorp) && notBlank(conversation.getCorpId())
                && !currentCorp.equalsIgnoreCase(conversation.getCorpId())) {
            throw new BizException(409, "该会话属于历史企业主体，无法在当前企业下发送；请查看历史会话，或邀请客户重新发起会话");
        }
        WecomMessage lastIn = messageMapper.selectOne(new LambdaQueryWrapper<WecomMessage>()
                .eq(WecomMessage::getOrgId, orgId)
                .eq(WecomMessage::getExternalUserId, externalUserId)
                .eq(WecomMessage::getDirection, "IN")
                .eq(notBlank(openKfId), WecomMessage::getOpenKfId, openKfId)
                .orderByDesc(WecomMessage::getSendTime)
                .orderByDesc(WecomMessage::getId)
                .last("limit 1"));
        LocalDateTime last = lastIn == null ? null
                : (lastIn.getSendTime() != null ? lastIn.getSendTime() : lastIn.getCreatedAt());
        if (last == null || last.plusHours(48).isBefore(LocalDateTime.now())) {
            throw new BizException(409, "客户超过 48 小时未发送消息，无法继续回复；请邀请客户重新发送一条消息后再联系");
        }
    }

    /**
     * 发送图片 / 语音 / 视频 / 文件：先上传企微临时素材，再用客服接口发出，同时本地留档便于回看
     */
    @Transactional
    public WecomMessage sendMedia(Long orgId, String externalUserId, String openKfId, MultipartFile file) {
        if (!notBlank(externalUserId)) {
            throw new BizException("请选择会话");
        }
        if (file == null || file.isEmpty()) {
            throw new BizException("请选择要发送的图片或文件");
        }
        if (file.getSize() > 20L * 1024 * 1024) {
            throw new BizException("文件不能超过 20MB");
        }
        WecomConfig config = requireChatConfig(orgId);
        String token = accessToken(config);
        WecomConversation conversation = findConversation(orgId, externalUserId, openKfId);
        String kfId = notBlank(openKfId) ? openKfId
                : (conversation != null && notBlank(conversation.getOpenKfId())
                ? conversation.getOpenKfId() : config.getOpenKfId());
        if (notBlank(kfId) && !kfId.equals(openKfId)) {
            conversation = findConversation(orgId, externalUserId, kfId);
        }
        assertConversationSendable(orgId, conversation, externalUserId, kfId);
        if (conversation != null) {
            claimOnManualReply(orgId, conversation);
        }
        String original = notBlank(file.getOriginalFilename()) ? file.getOriginalFilename() : "file";
        String ext = extensionOf(original, "bin");
        String msgType = classifyMedia(ext);
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new BizException("读取文件失败");
        }
        MediaFile saved = saveLocal(orgId, bytes, ext);
        String wecomType = switch (msgType) {
            case "image" -> "image";
            case "voice" -> "voice";
            case "video" -> "video";
            default -> "file";
        };
        String mediaId = uploadMedia(token, wecomType, original, file.getContentType(), bytes);

        ObjectNode body = objectMapper.createObjectNode();
        body.put("touser", externalUserId);
        body.put("open_kfid", kfId);
        body.put("msgtype", msgType);
        switch (msgType) {
            case "image" -> body.putObject("image").put("media_id", mediaId);
            case "voice" -> body.putObject("voice").put("media_id", mediaId);
            case "video" -> {
                ObjectNode video = body.putObject("video");
                video.put("media_id", mediaId);
                video.put("title", original);
            }
            default -> body.putObject("file").put("media_id", mediaId);
        }
        JsonNode data = callPostRetry(token, "/kf/send_msg", body);

        WecomMessage message = new WecomMessage();
        message.setOrgId(orgId);
        message.setExternalUserId(externalUserId);
        message.setOpenKfId(kfId);
        message.setDirection("OUT");
        message.setMsgType(msgType);
        message.setContent(contentOfMedia(msgType, original));
        message.setMediaPath(saved.url());
        message.setMediaId(mediaId);
        message.setFileName(original);
        String msgId = data.path("msgid").asText("");
        message.setMsgId(msgId.isBlank() ? "out-media-" + UUID.randomUUID() : msgId);
        message.setAutoReply(0);
        message.setSendTime(LocalDateTime.now());
        message.setCreatedAt(LocalDateTime.now());
        messageMapper.insert(message);
        touchConversation(orgId, externalUserId, kfId, message.getContent(), message.getSendTime(), false);
        return message;
    }

    /**
     * 拉取家长发来的图片 / 语音 / 视频 / 文件，存到本地文件目录，前端可直接播放或下载
     */
    private void attachIncomingMedia(WecomMessage message, JsonNode msg, String type,
                                     String token, Long orgId) {
        String mediaId = msg.path(type).path("media_id").asText("");
        if (!notBlank(mediaId)) {
            return;
        }
        message.setMediaId(mediaId);
        String filename = msg.path("file").path("filename").asText("");
        if (notBlank(filename)) {
            message.setFileName(filename);
        }
        try {
            byte[] bytes = downloadMedia(token, mediaId);
            if (bytes == null || bytes.length == 0) {
                return;
            }
            String ext = switch (type) {
                case "image" -> "jpg";
                case "voice" -> "amr";
                case "video" -> "mp4";
                default -> extensionOf(filename, "bin");
            };
            MediaFile saved = saveLocal(orgId, bytes, ext);
            message.setMediaPath(saved.url());
            if (!notBlank(filename)) {
                message.setFileName(saved.name());
            }
        } catch (Exception e) {
            log.warn("wecom media download failed: {}", e.getMessage());
        }
    }

    /**
     * 单条消息的媒体字节：语音 / 图片 / 文件回看都走这里。
     * 先读本地落盘文件；历史消息本地没落盘（下载失败或换过服务器）时按 media_id 回企微补拉一次并补写路径。
     */
    public MediaPayload messageMedia(Long orgId, Long messageId) {
        return messageMedia(orgId, messageId, null);
    }

    /**
     * 语音等媒体读取；format=wav 时把 AMR/AWB 转成浏览器可直接播放的 WAV。
     * 转换依赖服务器上的独立 ffmpeg（默认 /opt/qiming-ai/bin/ffmpeg，可用 -Dqm.ffmpeg 覆盖），
     * 转换失败时回退原始字节，由前端给出下载入口。
     */
    public MediaPayload messageMedia(Long orgId, Long messageId, String format) {
        WecomMessage message = messageId == null ? null : messageMapper.selectById(messageId);
        if (message == null || !Objects.equals(message.getOrgId(), orgId)) {
            throw new BizException(404, "消息不存在或无权查看");
        }
        LocalMedia local = readLocalMedia(orgId, message.getMediaPath());
        byte[] bytes = local == null ? null : local.bytes();
        String ext = local == null ? "" : local.ext();
        if ((bytes == null || bytes.length == 0) && notBlank(message.getMediaId())) {
            try {
                WecomConfig config = requireConfig(orgId);
                bytes = downloadMedia(accessToken(config), message.getMediaId());
                if (bytes != null && bytes.length > 0) {
                    ext = switch (safe(message.getMsgType())) {
                        case "image" -> "jpg";
                        case "voice" -> "amr";
                        case "video" -> "mp4";
                        default -> extensionOf(message.getFileName(), "bin");
                    };
                    MediaFile saved = saveLocal(orgId, bytes, ext);
                    message.setMediaPath(saved.url());
                    messageMapper.updateById(message);
                }
            } catch (Exception e) {
                log.warn("wecom media fetch on demand failed id={}: {}", messageId, e.getMessage());
            }
        }
        if (bytes == null || bytes.length == 0) {
            throw new BizException(404, "这条消息的媒体文件已丢失，请让对方重新发送");
        }
        if (!notBlank(ext)) {
            ext = extensionOf(message.getFileName(), "bin");
        }
        String name = notBlank(message.getFileName()) ? message.getFileName() : "message." + ext;
        if ("wav".equalsIgnoreCase(format) && ("amr".equalsIgnoreCase(ext) || "awb".equalsIgnoreCase(ext))) {
            byte[] wav = convertToWav(bytes);
            if (wav != null && wav.length > 0) {
                return new MediaPayload(wav, "audio/wav", "voice.wav");
            }
        }
        return new MediaPayload(bytes, mediaContentType(ext), name);
    }

    /**
     * AMR/AWB 转 WAV：浏览器无法直接播放微信语音，用独立 ffmpeg 转码后由原生 audio 播放。
     * 找不到 ffmpeg 或转码失败返回 null，调用方回退原始文件。
     */
    private byte[] convertToWav(byte[] source) {
        String ffmpeg = System.getProperty("qm.ffmpeg", "/opt/qiming-ai/bin/ffmpeg");
        File bin = new File(ffmpeg);
        if (!bin.canExecute()) {
            log.warn("wecom voice convert skipped: ffmpeg not executable at {}", ffmpeg);
            return null;
        }
        Path input = null;
        Path output = null;
        try {
            input = Files.createTempFile("qm-voice-", ".amr");
            output = Files.createTempFile("qm-voice-", ".wav");
            Files.write(input, source);
            Process process = new ProcessBuilder(bin.getAbsolutePath(), "-hide_banner", "-loglevel", "error",
                    "-y", "-i", input.toString(), "-ar", "16000", "-ac", "1", output.toString())
                    .redirectErrorStream(true)
                    .start();
            boolean finished = process.waitFor(8, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                log.warn("wecom voice convert timeout");
                return null;
            }
            if (process.exitValue() != 0) {
                log.warn("wecom voice convert failed exit={}", process.exitValue());
                return null;
            }
            return Files.readAllBytes(output);
        } catch (Exception e) {
            log.warn("wecom voice convert error: {}", e.getMessage());
            return null;
        } finally {
            try {
                if (input != null) Files.deleteIfExists(input);
                if (output != null) Files.deleteIfExists(output);
            } catch (IOException ignored) {
                // 临时文件清理失败不影响返回
            }
        }
    }

    public record MediaPayload(byte[] bytes, String contentType, String filename) {
    }

    private record LocalMedia(byte[] bytes, String ext) {
    }

    /**
     * 读取 /api/files 下的本地媒体；只允许读当前机构目录，避免越权读别家文件
     */
    private LocalMedia readLocalMedia(Long orgId, String url) {
        if (!notBlank(url) || !url.startsWith("/api/files/")) {
            return null;
        }
        try {
            String relative = url.substring("/api/files/".length());
            int query = relative.indexOf('?');
            if (query >= 0) {
                relative = relative.substring(0, query);
            }
            Path base = Paths.get(uploadDir, String.valueOf(orgId)).toAbsolutePath().normalize();
            Path path = Paths.get(uploadDir, relative.split("/")).toAbsolutePath().normalize();
            if (!path.startsWith(base) || !Files.isReadable(path)) {
                return null;
            }
            String name = path.getFileName() == null ? "" : path.getFileName().toString();
            return new LocalMedia(Files.readAllBytes(path), extensionOf(name, "bin"));
        } catch (Exception e) {
            log.warn("read local media failed {}: {}", url, e.getMessage());
            return null;
        }
    }

    /**
     * 媒体类型按实际格式返回：微信客服语音是 AMR，浏览器不能直接播放，前端据此决定解码还是给下载入口
     */
    private String mediaContentType(String ext) {
        return switch (ext == null ? "" : ext.toLowerCase()) {
            case "amr" -> "audio/amr";
            case "awb" -> "audio/amr-wb";
            case "silk" -> "audio/silk";
            case "mp3" -> "audio/mpeg";
            case "wav" -> "audio/wav";
            case "m4a", "aac" -> "audio/mp4";
            case "ogg", "oga" -> "audio/ogg";
            case "webm" -> "audio/webm";
            case "mp4", "mov" -> "video/mp4";
            case "jpg", "jpeg" -> "image/jpeg";
            case "png" -> "image/png";
            case "gif" -> "image/gif";
            case "webp" -> "image/webp";
            case "pdf" -> "application/pdf";
            default -> "application/octet-stream";
        };
    }

    private record MediaFile(String url, String name) {
    }

    private byte[] downloadMedia(String token, String mediaId) throws Exception {
        String url = API + "/media/get?access_token=" + encode(token) + "&media_id=" + encode(mediaId);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .GET()
                .build();
        HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
        String contentType = response.headers().firstValue("Content-Type").orElse("");
        if (contentType.startsWith("application/json") || contentType.startsWith("text/plain")) {
            log.warn("wecom media rejected: {}", new String(response.body(), StandardCharsets.UTF_8));
            return null;
        }
        return response.body();
    }

    private MediaFile saveLocal(Long orgId, byte[] bytes, String ext) {
        String name = UUID.randomUUID().toString().replace("-", "") + "." + ext;
        Path dir = Paths.get(uploadDir, String.valueOf(orgId), LocalDate.now().toString())
                .toAbsolutePath().normalize();
        try {
            Files.createDirectories(dir);
            Files.write(dir.resolve(name), bytes);
        } catch (IOException e) {
            throw new BizException(500, "媒体文件保存失败：" + e.getMessage());
        }
        return new MediaFile("/api/files/" + orgId + "/" + LocalDate.now() + "/" + name, name);
    }

    private String uploadMedia(String token, String type, String filename, String contentType, byte[] bytes) {
        String boundary = "----Qiming" + UUID.randomUUID().toString().replace("-", "");
        String url = API + "/media/upload?access_token=" + encode(token) + "&type=" + encode(type);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            String safeName = filename.replace("\"", "").replace("\r", "").replace("\n", "");
            out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(("Content-Disposition: form-data; name=\"media\"; filename=\"" + safeName + "\"\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            out.write(("Content-Type: " + (notBlank(contentType) ? contentType : "application/octet-stream") + "\r\n\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            out.write(bytes);
            out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new BizException("组装上传数据失败");
        }
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(60))
                    .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()))
                    .build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode data = objectMapper.readTree(response.body());
            int errcode = data.path("errcode").asInt(0);
            if (errcode != 0) {
                throw new BizException(502, friendlyError(errcode, data.path("errmsg").asText("")));
            }
            String mediaId = data.path("media_id").asText("");
            if (!notBlank(mediaId)) {
                throw new BizException(502, "企微未返回 media_id，请检查素材格式与大小");
            }
            return mediaId;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(502, "企微上传素材失败：" + e.getMessage());
        }
    }

    private String contentOfMedia(String msgType, String filename) {
        return switch (msgType) {
            case "image" -> "[图片]";
            case "voice" -> "[语音]";
            case "video" -> "[视频]";
            case "file" -> "[文件] " + (filename == null ? "" : filename);
            default -> "[消息]";
        };
    }

    private String classifyMedia(String ext) {
        String value = ext == null ? "" : ext.toLowerCase();
        if (List.of("jpg", "jpeg", "png", "gif", "webp", "bmp").contains(value)) {
            return "image";
        }
        if (List.of("amr", "mp3", "wav", "m4a", "silk", "ogg").contains(value)) {
            return "voice";
        }
        if (List.of("mp4", "mov").contains(value)) {
            return "video";
        }
        return "file";
    }

    private String extensionOf(String filename, String fallback) {
        if (filename == null) {
            return fallback;
        }
        int idx = filename.lastIndexOf('.');
        if (idx < 0 || idx == filename.length() - 1) {
            return fallback;
        }
        String ext = filename.substring(idx + 1).toLowerCase();
        return ext.length() > 8 ? fallback : ext;
    }

    /**
     * 企微回调：GET 用于 URL 校验，POST 接收客服消息事件后拉取 sync_msg
     * orgId 为空时按签名自动匹配企业（多企业共用同一回调地址）
     */
    public String verifyCallback(Long orgId, String signature, String timestamp, String nonce, String echostr) {
        WecomConfig config = resolveCallbackConfig(orgId, signature, timestamp, nonce, echostr);
        if (config == null) {
            throw new BizException(403, "回调校验失败：未匹配到企业，请检查 Token 与 EncodingAESKey");
        }
        if (!notBlank(config.getToken()) || !notBlank(config.getEncodingAesKey())) {
            throw new BizException(403, "企业微信回调未配置 Token / EncodingAESKey");
        }
        if (!notBlank(echostr)) {
            return "ok";
        }
        if (!WecomCrypto.verify(config.getToken(), timestamp, nonce, echostr, signature)) {
            throw new BizException(403, "回调签名校验失败");
        }
        try {
            return WecomCrypto.decrypt(config.getEncodingAesKey(), echostr);
        } catch (Exception e) {
            throw new BizException(400, "回调校验消息解密失败，请检查 EncodingAESKey");
        }
    }

    private WecomConfig resolveCallbackConfig(Long orgId, String signature, String timestamp,
                                              String nonce, String encrypt) {
        if (orgId != null) {
            WecomConfig config = config(orgId);
            // 服务商代管的机构由服务商回调接口处理，不再消费自营回调，避免新旧两套同时拉游标
            return config == null || providerManaged(config) ? null : config;
        }
        List<WecomConfig> all = configMapper.selectList(new LambdaQueryWrapper<WecomConfig>()
                        .eq(WecomConfig::getEnabled, 1).orderByAsc(WecomConfig::getId)).stream()
                .filter(candidate -> !providerManaged(candidate))
                .toList();
        if (all.size() == 1) {
            return all.get(0);
        }
        for (WecomConfig candidate : all) {
            if (notBlank(candidate.getToken())
                    && WecomCrypto.verify(candidate.getToken(), timestamp, nonce, encrypt, signature)) {
                return candidate;
            }
        }
        return null;
    }

    public String handleCallback(Long orgId, String signature, String timestamp, String nonce, String xml) {
        // 非法 XML / 缺 Encrypt 返回 400；验签失败返回 403；处理异常返回 5xx 可重试错误，不能一律 200 success 吞掉
        if (!WecomCrypto.isValidXml(xml)) {
            throw new BizException(400, "微信客服回调 XML 格式不合法");
        }
        String encrypt = WecomCrypto.extract(xml, "Encrypt");
        if (!notBlank(encrypt)) {
            throw new BizException(400, "微信客服回调 XML 缺少 Encrypt 节点");
        }
        WecomConfig config = resolveCallbackConfig(orgId, signature, timestamp, nonce, encrypt);
        if (config == null || !notBlank(config.getToken()) || !notBlank(config.getEncodingAesKey())) {
            log.warn("wecom callback cannot resolve tenant, signature={}", signature);
            throw new BizException(403, "微信客服回调签名校验失败或未匹配到企业配置");
        }
        if (!WecomCrypto.verify(config.getToken(), timestamp, nonce, encrypt, signature)) {
            log.warn("wecom callback signature mismatch org={}", config.getOrgId());
            throw new BizException(403, "微信客服回调签名校验失败");
        }
        String plain;
        try {
            plain = WecomCrypto.decrypt(config.getEncodingAesKey(), encrypt);
        } catch (Exception e) {
            log.warn("wecom callback decrypt failed org={}: {}", config.getOrgId(), e.getMessage());
            throw new BizException(400, "微信客服回调消息解密失败，请检查 EncodingAESKey");
        }
        String receiveId = WecomCrypto.receiveId(config.getEncodingAesKey(), encrypt);
        if (notBlank(config.getCorpId()) && notBlank(receiveId) && !receiveId.equals(config.getCorpId())) {
            log.warn("wecom callback receiveId mismatch: {}", receiveId);
        }
        String event = WecomCrypto.extract(plain, "Event");
        if ("kf_msg_or_event".equalsIgnoreCase(event)) {
            final String callbackToken = WecomCrypto.extract(plain, "Token");
            final String openKfId = WecomCrypto.extract(plain, "OpenKfId");
            final Long tenantId = config.getOrgId();
            final WecomConfig callbackConfig = config;
            // 企微要求 5 秒内应答，否则会重试多次回调；这里立即返回 success，同步与自动回复放到后台线程执行
            try {
                callbackExecutor.submit(() -> processCallbackSync(callbackConfig, callbackToken, openKfId, tenantId));
            } catch (Exception e) {
                log.warn("wecom callback dispatch failed org={}: {}", tenantId, e.getMessage());
                throw new BizException(500, "微信客服回调处理繁忙，请稍后重试");
            }
            return "success";
        }
        // 客户联系事件（加好友/删好友/编辑客户）可能被企微推到同一个自建应用接收消息回调：
        // 之前这里只处理 kf_msg_or_event，其他事件直接 return success 丢弃，导致没有实时入池和 WelcomeCode 欢迎语
        String infoType = WecomCrypto.extract(plain, "InfoType");
        String changeType = WecomCrypto.extract(plain, "ChangeType");
        String externalUserId = WecomCrypto.extract(plain, "ExternalUserID");
        boolean customerEvent = "change_external_contact".equalsIgnoreCase(event)
                || "change_external_contact".equalsIgnoreCase(infoType)
                || ((!notBlank(event) && notBlank(externalUserId)) && notBlank(changeType));
        if (customerEvent) {
            String toUser = WecomCrypto.extract(plain, "ToUserName");
            return wecomCustomerService.handleSharedCallbackEvent(plain, toUser, receiveId);
        }
        // 通讯录变更回调：实时触发一次安全组织同步（新增/修改/离职成员、部门变更）
        boolean orgChangeEvent = "change_contact".equalsIgnoreCase(event) || "change_contact".equalsIgnoreCase(infoType);
        if (orgChangeEvent) {
            final Long tenantId = config.getOrgId();
            try {
                WecomOrgSyncService orgSync = orgSyncServiceProvider.getIfAvailable();
                if (orgSync != null) {
                    callbackExecutor.submit(() -> {
                        try {
                            orgSync.apply(tenantId, null, "CALLBACK");
                        } catch (Exception e) {
                            log.debug("wecom org callback sync skipped org={}: {}", tenantId, e.getMessage());
                        }
                    });
                }
            } catch (Exception e) {
                log.warn("wecom org callback dispatch failed org={}: {}", tenantId, e.getMessage());
            }
            return "success";
        }
        return "success";
    }

    private void processCallbackSync(WecomConfig config, String callbackToken, String openKfId, Long tenantId) {
        WecomAccessCenterService accessCenter = accessCenterProvider.getIfAvailable();
        if (accessCenter != null && !accessCenter.isCapabilityEnabled(tenantId, "WECOM_KF")) {
            log.info("wecom kf callback skipped: capability disabled org={}", tenantId);
            return;
        }
        LoginUser previous = UserContext.current();
        try {
            if (previous == null) {
                // 企微回调线程没有登录态：临时补系统上下文，AI 自动接待与图片识别才能正常扣额度/记日志
                UserContext.set(new LoginUser(null, tenantId, "企微自动回复", "SYSTEM"));
            }
            try {
                String token = accessToken(config);
                refreshKfAccounts(config, token, tenantId);
                if (notBlank(openKfId)) {
                    WecomKf kf = kfMapper.selectOne(new LambdaQueryWrapper<WecomKf>()
                            .eq(WecomKf::getOrgId, tenantId)
                            .eq(WecomKf::getOpenKfId, openKfId).last("limit 1"));
                    if (kf == null) {
                        kf = new WecomKf();
                        kf.setOrgId(tenantId);
                        kf.setOpenKfId(openKfId);
                        kfMapper.insert(kf);
                    }
                    syncKf(config, token, tenantId, openKfId, callbackToken, kf);
                } else {
                    syncAll(tenantId);
                }
                config.setLastSyncAt(LocalDateTime.now());
                configMapper.updateById(config);
                fillNicknames(config, token, tenantId);
            } catch (Exception e) {
                log.warn("wecom sync after callback failed", e);
            }
        } finally {
            if (previous == null) {
                UserContext.clear();
            } else {
                UserContext.set(previous);
            }
        }
    }

    /**
     * 渠道归因：家长扫码进入客服会话时，自动在公海建线索，并在意向曲线上留下起点。
     * 渠道所属校区会带到线索上，否则切换校区后渠道转化里的线索数会一直是 0。
     */
    private void attributeChannel(Long orgId, String externalUserId, String sceneParam) {
        if (!notBlank(externalUserId)) {
            return;
        }
        try {
            MktChannel channel = null;
            if (notBlank(sceneParam)) {
                channel = channelMapper.selectOne(new LambdaQueryWrapper<MktChannel>()
                        .eq(MktChannel::getOrgId, orgId)
                        .eq(MktChannel::getCode, sceneParam)
                        .last("limit 1"));
            }
            Long campusId = channel != null && channel.getCampusId() != null
                    ? channel.getCampusId() : defaultCampusId(orgId);

            // 已启用落地页扫码的渠道，扫码数在落地页统计；这里只兜底统计老的直连企微码，避免同一人重复计数
            if (channel != null) {
                Long landingScans = channelScanMapper.selectCount(new LambdaQueryWrapper<MktChannelScan>()
                        .eq(MktChannelScan::getOrgId, orgId)
                        .eq(MktChannelScan::getChannelId, channel.getId()));
                if (landingScans == null || landingScans == 0) {
                    channel.setScanCount((channel.getScanCount() == null ? 0 : channel.getScanCount()) + 1);
                    channelMapper.updateById(channel);
                }
            }

            Lead exists = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                    .eq(Lead::getOrgId, orgId)
                    .eq(Lead::getExternalUserId, externalUserId)
                    .last("limit 1"));
            if (exists != null) {
                // 之前扫码没记上渠道 / 校区的线索，这次按渠道补齐，避免渠道转化永远统计不到
                boolean dirty = false;
                if (channel != null && !notBlank(exists.getChannelCode())) {
                    exists.setChannelCode(channel.getCode());
                    exists.setRemark(appendRemark(exists.getRemark(), "扫码进入渠道：" + channel.getName()));
                    dirty = true;
                }
                if (exists.getCampusId() == null && campusId != null) {
                    exists.setCampusId(campusId);
                    dirty = true;
                }
                if (dirty) {
                    exists.setUpdatedAt(LocalDateTime.now());
                    leadMapper.updateById(exists);
                }
                if (channel != null && dirty) {
                    channel.setLeadCount((channel.getLeadCount() == null ? 0 : channel.getLeadCount()) + 1);
                    channelMapper.updateById(channel);
                }
                return;
            }
            Lead lead = new Lead();
            lead.setOrgId(orgId);
            lead.setCampusId(campusId);
            lead.setChildName("微信客户" + tail(externalUserId));
            lead.setParentName("待补充");
            // source 列只有 16 个字符，渠道名放备注，避免名称过长导致线索写不进去
            lead.setSource("WECHAT");
            lead.setChannelCode(channel == null ? sceneParam : channel.getCode());
            lead.setRemark(channel == null ? "扫码进入微信客服" : "扫码进入渠道：" + channel.getName());
            lead.setExternalUserId(externalUserId);
            lead.setStage("NEW");
            lead.setIntentLevel("C");
            lead.setIntentScore(35);
            lead.setDeleted(0);
            lead.setCreatedAt(LocalDateTime.now());
            lead.setUpdatedAt(LocalDateTime.now());
            leadMapper.insert(lead);

            LeadIntentLog intent = new LeadIntentLog();
            intent.setOrgId(orgId);
            intent.setLeadId(lead.getId());
            intent.setScore(35);
            intent.setLevel("C");
            intent.setReason("扫码进入" + (channel == null ? "微信客服" : "渠道 " + channel.getName()) + "，自动进入公海");
            intent.setSource("CHANNEL");
            intent.setCreatedAt(LocalDateTime.now());
            intentLogMapper.insert(intent);

            if (channel != null) {
                channel.setLeadCount((channel.getLeadCount() == null ? 0 : channel.getLeadCount()) + 1);
                channelMapper.updateById(channel);
            }
            log.info("wecom channel lead created id={} channel={} campus={}",
                    lead.getId(), lead.getChannelCode(), lead.getCampusId());
        } catch (Exception e) {
            log.warn("wecom channel attribution failed: {}", e.getMessage(), e);
        }
    }

    /**
     * 备注追加：老线索补渠道归因时保留原备注
     */
    private String appendRemark(String origin, String extra) {
        if (!notBlank(origin)) {
            return extra;
        }
        if (origin.contains(extra)) {
            return origin;
        }
        String merged = origin + "；" + extra;
        return merged.length() > 400 ? merged.substring(0, 400) : merged;
    }

    /**
     * 回调线程里没有登录上下文，只能按机构取默认校区
     */
    private Long defaultCampusId(Long orgId) {        Long campusId = campusService.defaultCampusId(orgId);
        return campusId == null || campusId <= 0 ? null : campusId;
    }

    private void touchConversation(Long orgId, String externalUserId, String openKfId, String content,
                                   LocalDateTime time, boolean incoming) {
        WecomConversation conversation = findConversation(orgId, externalUserId, openKfId);
        String currentCorp = currentCorpId(orgId);
        String currentMode = currentAccessMode(orgId);
        if (conversation == null) {
            conversation = new WecomConversation();
            conversation.setOrgId(orgId);
            conversation.setCorpId(currentCorp);
            conversation.setAccessMode(currentMode);
            conversation.setExternalUserId(externalUserId);
            conversation.setOpenKfId(openKfId);
            conversation.setCreatedAt(LocalDateTime.now());
            conversation.setLastMessage(truncate(content));
            conversation.setLastMessageTime(time);
            conversation.setReplyStatus(incoming ? REPLY_PENDING : REPLY_DONE);
            conversationMapper.insert(conversation);
            return;
        }
        if (notBlank(currentCorp)) {
            conversation.setCorpId(currentCorp);
            conversation.setAccessMode(currentMode);
        }
        conversation.setLastMessage(truncate(content));
        conversation.setLastMessageTime(time);
        if (notBlank(openKfId)) {
            conversation.setOpenKfId(openKfId);
        }
        // 会话状态只表达「谁该回」：家长发来即待回复，任何出站消息（人工或 AI）转为已回复
        conversation.setReplyStatus(incoming ? REPLY_PENDING : REPLY_DONE);
        conversationMapper.updateById(conversation);
        if (incoming && HANDOFF_CLOSED.equals(conversation.getHandoffStatus())
                && !notBlank(conversation.getHandoffServicerUserId())) {
            // 平台内人工已结束规则（独立版 / 联合版无接待人员）：24 小时内家长再发消息回到原坐席，超过 24 小时或原坐席不可用则自动交回 AI
            reopenClosedHandoff(orgId, conversation, content);
        }
    }

    /**
     * 人工已结束后的再进入规则：结束 24 小时内家长再发消息，若原坐席仍在本机构在职则回到原坐席；
     * 超过 24 小时或原坐席不可用则自动交回 AI 接待。
     */
    private void reopenClosedHandoff(Long orgId, WecomConversation conversation, String content) {
        if (conversation == null || conversation.getId() == null) {
            return;
        }
        try {
            LocalDateTime closedAt = conversation.getClosedAt() != null
                    ? conversation.getClosedAt() : conversation.getHandoffAt();
            boolean sameAgent = conversation.getAssignedAgentId() != null
                    && agentEligible(userMapper.selectById(conversation.getAssignedAgentId()), orgId);
            if (sameAgent && closedAt != null && closedAt.isAfter(LocalDateTime.now().minusHours(24))) {
                String brief = content == null ? "" : content.trim();
                if (brief.length() > 400) {
                    brief = brief.substring(0, 400);
                }
                conversationMapper.update(null, new LambdaUpdateWrapper<WecomConversation>()
                        .eq(WecomConversation::getId, conversation.getId())
                        .set(WecomConversation::getHandoffStatus, HANDOFF_HUMAN)
                        .set(WecomConversation::getClosedAt, null)
                        .set(WecomConversation::getClaimedAt, LocalDateTime.now())
                        .set(WecomConversation::getHandoffNote, brief)
                        .set(WecomConversation::getReplyStatus, REPLY_PENDING));
                conversation.setHandoffStatus(HANDOFF_HUMAN);
                conversation.setClosedAt(null);
                log.info("wecom closed handoff reopened to same agent org={} external={} agent={}",
                        orgId, conversation.getExternalUserId(), conversation.getAssignedAgentId());
                return;
            }
            conversationMapper.update(null, new LambdaUpdateWrapper<WecomConversation>()
                    .eq(WecomConversation::getId, conversation.getId())
                    .set(WecomConversation::getHandoffStatus, HANDOFF_AI)
                    .set(WecomConversation::getAssignedAgentId, null)
                    .set(WecomConversation::getHandoffAt, null)
                    .set(WecomConversation::getClaimedAt, null)
                    .set(WecomConversation::getClosedAt, null)
                    .set(WecomConversation::getHandoffNote, "")
                    .set(WecomConversation::getReplyStatus, REPLY_PENDING));
            conversation.setHandoffStatus(HANDOFF_AI);
            conversation.setAssignedAgentId(null);
            conversation.setClosedAt(null);
            log.info("wecom closed handoff auto resumed AI org={} external={}",
                    orgId, conversation.getExternalUserId());
        } catch (Exception e) {
            log.warn("wecom reopen closed handoff failed: {}", e.getMessage());
        }
    }

    /**
     * 只更新会话状态字段：用旧对象整体回写会把最后一条消息覆盖回旧值
     */
    private void touchReplyStatus(Long conversationId, String status) {
        if (conversationId == null) {
            return;
        }
        conversationMapper.update(null, new LambdaUpdateWrapper<WecomConversation>()
                .eq(WecomConversation::getId, conversationId)
                .set(WecomConversation::getReplyStatus, status));
    }

    /**
     * 联合版会话状态变更事件（session_status_change，仅接待人员在企微客户端操作触发）：
     * change_type 1 从接待池接入 / 2 转接 / 4 重新接入已结束或已转接会话：handoff_status=HUMAN，
     * assigned_agent_id 更新为 new_servicer_userid 映射的平台员工，handoff_servicer_userid 记录企微接待人员 userid；
     * change_type 3 结束会话：清空人工接待状态并恢复为 AI（沿用现有枚举值，不新增状态字符串）。
     */
    private void handleSessionStatusChange(Long orgId, String token, String openKfId,
                                           String externalUserId, JsonNode event) {
        int changeType = event.path("change_type").asInt(0);
        String newServicer = event.path("new_servicer_userid").asText("");
        String oldServicer = event.path("old_servicer_userid").asText("");
        if (!notBlank(externalUserId)) {
            log.warn("wecom session_status_change missing external_userid org={} kf={} type={}",
                    orgId, openKfId, changeType);
            return;
        }
        WecomConversation conversation = findConversation(orgId, externalUserId, openKfId);
        if (conversation == null) {
            conversation = findConversation(orgId, externalUserId, "");
        }
        if (conversation == null) {
            log.warn("wecom session_status_change conversation not found org={} kf={} external={} type={}",
                    orgId, openKfId, externalUserId, changeType);
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        if (changeType == 1 || changeType == 2 || changeType == 4) {
            String servicer = notBlank(newServicer) ? newServicer : oldServicer;
            if (!notBlank(servicer)) {
                log.warn("wecom session_status_change missing servicer org={} kf={} external={} type={}",
                        orgId, openKfId, externalUserId, changeType);
            }
            SysUser staff = null;
            if (notBlank(servicer)) {
                staff = mapServicerToStaff(orgId, servicer, "");
                if (staff == null) {
                    staff = mapServicerToStaff(orgId, servicer, memberName(token, servicer));
                }
            }
            Long agentId = staff == null ? null : staff.getId();
            conversationMapper.update(null, new LambdaUpdateWrapper<WecomConversation>()
                    .eq(WecomConversation::getId, conversation.getId())
                    .set(WecomConversation::getHandoffStatus, HANDOFF_HUMAN)
                    .set(WecomConversation::getAssignedAgentId, agentId)
                    .set(WecomConversation::getHandoffServicerUserId, notBlank(servicer) ? servicer : null)
                    .set(WecomConversation::getHandoffAt,
                            conversation.getHandoffAt() == null ? now : conversation.getHandoffAt())
                    .set(WecomConversation::getClaimedAt, now)
                    .set(WecomConversation::getClosedAt, null));
            log.info("wecom session_status_change human org={} kf={} external={} type={} old={} new={} agent={}",
                    orgId, openKfId, externalUserId, changeType, oldServicer, servicer, agentId);
        } else if (changeType == 3) {
            clearWecomHumanHandoff(conversation.getId(), conversation);
            log.info("wecom session_status_change ended org={} kf={} external={} old={}",
                    orgId, openKfId, externalUserId, oldServicer);
        } else {
            log.debug("wecom session_status_change ignored org={} changeType={}", orgId, changeType);
        }
    }

    /** 根据企微回调事件更新消息状态：msg_send_fail 标 FAILED，user_recall_msg 标 RECALLED */
    private void markMessageStatus(Long orgId, String msgId, String status, Integer failType) {
        if (!notBlank(msgId)) {
            return;
        }
        try {
            LambdaUpdateWrapper<WecomMessage> update = new LambdaUpdateWrapper<WecomMessage>()
                    .eq(WecomMessage::getOrgId, orgId)
                    .eq(WecomMessage::getMsgId, msgId)
                    .set(WecomMessage::getSendStatus, status);
            if (failType != null) {
                update.set(WecomMessage::getFailType, failType);
            }
            messageMapper.update(null, update);
        } catch (Exception e) {
            log.warn("wecom mark message status failed msgid={} status={}: {}", msgId, status, e.getMessage());
        }
    }

    private void fillNicknames(WecomConfig config, String token, Long orgId) {
        List<WecomConversation> missing = conversationMapper.selectList(new LambdaQueryWrapper<WecomConversation>()
                .eq(WecomConversation::getOrgId, orgId)
                .isNotNull(WecomConversation::getExternalUserId)
                .ne(WecomConversation::getExternalUserId, "")
                .and(w -> w.isNull(WecomConversation::getNickname).or().eq(WecomConversation::getNickname, ""))
                .last("limit 50"));
        if (missing.isEmpty()) {
            return;
        }
        ObjectNode body = objectMapper.createObjectNode();
        ArrayNode ids = body.putArray("external_userid_list");
        missing.stream()
                .map(WecomConversation::getExternalUserId)
                .filter(this::notBlank)
                .distinct()
                .forEach(ids::add);
        if (ids.isEmpty()) {
            return;
        }
        try {
            JsonNode data = callPost(token, "/kf/customer/batchget", body);
            Map<String, String> nicknames = new HashMap<>();
            data.path("customer_list").forEach(node -> nicknames.put(
                    node.path("external_userid").asText(), node.path("nickname").asText("")));
            for (WecomConversation conversation : missing) {
                String nickname = nicknames.get(conversation.getExternalUserId());
                if (notBlank(nickname)) {
                    conversation.setNickname(nickname);
                    conversationMapper.updateById(conversation);
                }
            }
        } catch (Exception e) {
            log.warn("wecom nickname fetch failed: {}", e.getMessage());
        }
    }

    /**
     * 按「客户 + 客服」重建会话，修复历史上被合并的会话
     */
    private void rebuildConversations(Long orgId, String defaultKfId) {
        List<WecomMessage> all = messageMapper.selectList(new LambdaQueryWrapper<WecomMessage>()
                .eq(WecomMessage::getOrgId, orgId).orderByAsc(WecomMessage::getId));
        Map<String, List<WecomMessage>> grouped = new LinkedHashMap<>();
        for (WecomMessage message : all) {
            if (!notBlank(message.getExternalUserId())) {
                continue;
            }
            String kfId = notBlank(message.getOpenKfId()) ? message.getOpenKfId() : defaultKfId;
            if (!notBlank(kfId)) {
                continue;
            }
            grouped.computeIfAbsent(message.getExternalUserId() + "|" + kfId, k -> new ArrayList<>()).add(message);
        }
        for (Map.Entry<String, List<WecomMessage>> entry : grouped.entrySet()) {
            String[] keys = entry.getKey().split("\\|", 2);
            String externalUserId = keys[0];
            String kfId = keys[1];
            List<WecomMessage> list = entry.getValue();
            WecomMessage last = list.get(list.size() - 1);
            String status = replyStatusOf(last);
            WecomConversation conversation = findConversation(orgId, externalUserId, kfId);
            if (conversation == null) {
                conversation = new WecomConversation();
                conversation.setOrgId(orgId);
                conversation.setExternalUserId(externalUserId);
                conversation.setOpenKfId(kfId);
                conversation.setNickname(deriveNickname(orgId, externalUserId));
                conversation.setLastMessage(truncate(last.getContent()));
                conversation.setLastMessageTime(last.getSendTime());
                conversation.setReplyStatus(status);
                conversation.setCreatedAt(LocalDateTime.now());
                conversationMapper.insert(conversation);
            } else if (last.getId() != null && (conversation.getLastMessageTime() == null
                    || last.getSendTime() != null && last.getSendTime().isAfter(conversation.getLastMessageTime()))) {
                conversation.setLastMessage(truncate(last.getContent()));
                conversation.setLastMessageTime(last.getSendTime());
                conversation.setReplyStatus(status);
                conversationMapper.updateById(conversation);
            }
        }
    }

    /**
     * 按最后一条消息推断会话状态：入站=待回复，AI 自动发出的=AI 已回，其余出站=已回复
     */
    private String replyStatusOf(WecomMessage last) {
        if (last == null) {
            return null;
        }
        if ("IN".equals(last.getDirection())) {
            return REPLY_PENDING;
        }
        return last.getAutoReply() != null && last.getAutoReply() == 1 ? REPLY_AI : REPLY_DONE;
    }

    private String deriveNickname(Long orgId, String externalUserId) {        WecomConversation any = conversationMapper.selectList(new LambdaQueryWrapper<WecomConversation>()
                        .eq(WecomConversation::getOrgId, orgId)
                        .eq(WecomConversation::getExternalUserId, externalUserId)
                        .isNotNull(WecomConversation::getNickname)
                        .ne(WecomConversation::getNickname, "")
                        .last("limit 1"))
                .stream().findFirst().orElse(null);
        return any == null ? null : any.getNickname();
    }

    /**
     * 历史消息补齐客服归属，避免同一条消息出现在多个客服会话里
     */
    private void backfillMessageKf(Long orgId, String defaultKfId) {
        List<WecomMessage> empty = messageMapper.selectList(new LambdaQueryWrapper<WecomMessage>()
                .eq(WecomMessage::getOrgId, orgId)
                .and(w -> w.isNull(WecomMessage::getOpenKfId).or().eq(WecomMessage::getOpenKfId, ""))
                .last("limit 500"));
        for (WecomMessage message : empty) {
            List<WecomConversation> conversations = conversationMapper.selectList(
                    new LambdaQueryWrapper<WecomConversation>()
                            .eq(WecomConversation::getOrgId, orgId)
                            .eq(WecomConversation::getExternalUserId, message.getExternalUserId())
                            .isNotNull(WecomConversation::getOpenKfId)
                            .ne(WecomConversation::getOpenKfId, ""));
            String kfId = conversations.size() == 1 ? conversations.get(0).getOpenKfId() : defaultKfId;
            if (notBlank(kfId)) {
                message.setOpenKfId(kfId);
                messageMapper.updateById(message);
            }
        }
    }

    /**
     * 清理历史遗留的空客户会话
     */
    private void purgeEmptyConversations(Long orgId) {
        List<WecomConversation> empty = conversationMapper.selectList(new LambdaQueryWrapper<WecomConversation>()
                .eq(WecomConversation::getOrgId, orgId)
                .and(w -> w.isNull(WecomConversation::getExternalUserId)
                        .or().eq(WecomConversation::getExternalUserId, "")));
        empty.forEach(c -> conversationMapper.deleteById(c.getId()));
    }

    private WecomConversation findConversation(Long orgId, String externalUserId, String openKfId) {
        LambdaQueryWrapper<WecomConversation> query = new LambdaQueryWrapper<WecomConversation>()
                .eq(WecomConversation::getOrgId, orgId)
                .eq(WecomConversation::getExternalUserId, externalUserId);
        if (notBlank(openKfId)) {
            query.eq(WecomConversation::getOpenKfId, openKfId);
        } else {
            query.and(w -> w.isNull(WecomConversation::getOpenKfId).or().eq(WecomConversation::getOpenKfId, ""));
        }
        return conversationMapper.selectOne(query.last("limit 1"));
    }

    private boolean exists(Long orgId, String msgId) {
        return messageMapper.selectCount(new LambdaQueryWrapper<WecomMessage>()
                .eq(WecomMessage::getOrgId, orgId)
                .eq(WecomMessage::getMsgId, msgId)) > 0;
    }

    private WecomConfig requireConfig(Long orgId) {
        WecomConfig config = config(orgId);
        if (config == null) {
            throw new BizException("尚未配置企业微信：请填写企业ID 与 Secret（联合版填微信客服 Secret，独立版填独立版 Secret）");
        }
        if (providerManaged(config)) {
            // 防御：服务商代管只允许独立版，发现非法组合直接报错并告警，绝不落进联合版分支
            if (notBlank(config.getMode()) && !MODE_STANDALONE.equalsIgnoreCase(config.getMode())) {
                log.error("invalid wecom config combination on route: org={} accessMode=PROVIDER mode={}",
                        orgId, config.getMode());
                throw new BizException(500, "配置组合非法：服务商代管只能使用独立版，请到「服务商配置」重新授权或切换模式");
            }
            // 服务商代管：不要求机构自填 Secret，但必须存在有效授权绑定
            providerTokenService.corpAccessTokenByOrg(orgId);
            return config;
        }
        if (!notBlank(config.getCorpId()) || !notBlank(effectiveSecret(config))) {
            throw new BizException("尚未配置企业微信：请填写企业ID 与 Secret（联合版填微信客服 Secret，独立版填独立版 Secret）");
        }
        return config;
    }

    private WecomConfig requireChatConfig(Long orgId) {
        WecomConfig config = requireConfig(orgId);
        if (!notBlank(config.getOpenKfId())) {
            throw new BizException("尚未配置微信客服 ID（open_kfid），无法与家长微信聊天");
        }
        return config;
    }

    /**
     * 服务商代管切换/取消授权时清空该机构的自营 token 缓存与客服账号同步游标，
     * 避免新旧两套消费者同时拉 sync_msg 导致消息丢失。
     */
    public void clearOrgSyncState(Long orgId) {
        if (orgId == null) {
            return;
        }
        tokenCache.keySet().removeIf(key -> key.startsWith(orgId + ":"));
        kfMapper.update(null, new LambdaUpdateWrapper<WecomKf>()
                .eq(WecomKf::getOrgId, orgId)
                .set(WecomKf::getSyncCursor, null)
                .set(WecomKf::getLastSyncAt, null));
    }

    /**
     * 取消授权后的数据清理任务：
     * 按微信客服官方要求，服务商收到取消授权通知后必须删除该企业所有相关数据，
     * 因此授权信息 / token、消息、会话、已读、链接与客服账号路由统一彻底删除（不再默认脱敏保留）。
     */
    public Map<String, Object> cleanupOrgData(Long orgId, String policy) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orgId", orgId);
        result.put("policy", "DELETE");
        if (orgId == null) {
            result.put("message", "机构为空，无需清理");
            return result;
        }
        // 停止同步：清空 token 缓存与游标
        clearOrgSyncState(orgId);
        int messages = messageMapper.delete(new LambdaQueryWrapper<WecomMessage>().eq(WecomMessage::getOrgId, orgId));
        int conversations = conversationMapper.delete(new LambdaQueryWrapper<WecomConversation>()
                .eq(WecomConversation::getOrgId, orgId));
        conversationReadMapper.delete(new LambdaQueryWrapper<com.qiming.ai.entity.WecomConversationRead>()
                .eq(com.qiming.ai.entity.WecomConversationRead::getOrgId, orgId));
        aiLinkMapper.delete(new LambdaQueryWrapper<com.qiming.ai.entity.WecomAiLink>()
                .eq(com.qiming.ai.entity.WecomAiLink::getOrgId, orgId));
        int kfs = kfMapper.delete(new LambdaQueryWrapper<WecomKf>().eq(WecomKf::getOrgId, orgId));
        // 清空默认客服与最近同步时间，避免残留指向已删除企业的账号
        configMapper.update(null, new LambdaUpdateWrapper<WecomConfig>()
                .eq(WecomConfig::getOrgId, orgId)
                .set(WecomConfig::getOpenKfId, "")
                .set(WecomConfig::getLastSyncAt, null));
        result.put("messagesDeleted", messages);
        result.put("conversationsDeleted", conversations);
        result.put("kfDeleted", kfs);
        log.info("audit wecom org data cleanup org={} policy=DELETE messages={} conversations={} kfs={}",
                orgId, messages, conversations, kfs);
        return result;
    }

    private String sha256Hex(String text) {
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

    /**
     * 服务商模式数据回调：用被授权企业的 access_token 同步指定客服账号消息，复用现有 AI 自动回复等逻辑。
     */
    public void syncProviderKf(Long orgId, String openKfId, String callbackToken, String corpAccessToken) {
        if (orgId == null || !notBlank(openKfId) || !notBlank(corpAccessToken)) {
            return;
        }
        WecomConfig config = config(orgId);
        if (config == null) {
            config = new WecomConfig();
            config.setOrgId(orgId);
            config.setMode(MODE_STANDALONE);
            config.setAccessMode(ACCESS_PROVIDER);
            config.setEnabled(1);
            config.setHandoffStrategy(STRATEGY_LEAST_ACTIVE);
            config.setHandoffPrompt(1);
            config.setCardOnHandoff(0);
            config.setCardQrFallback(1);
            config.setAutoReply(1);
            config.setAutoReplyMax(15);
            config.setHumanDelay(1);
            config.setAiSuggest(1);
            configMapper.insert(config);
        }
        WecomKf kf = kfMapper.selectOne(new LambdaQueryWrapper<WecomKf>()
                .eq(WecomKf::getOrgId, orgId)
                .eq(WecomKf::getOpenKfId, openKfId)
                .last("limit 1"));
        if (kf != null && kf.getDisabled() != null && kf.getDisabled() == 1) {
            log.warn("wecom provider data sync skipped: kf account disabled org={} kf={}", orgId, openKfId);
            return;
        }
        if (kf == null) {
            kf = new WecomKf();
            kf.setOrgId(orgId);
            kf.setOpenKfId(openKfId);
            kf.setName(openKfId);
            kf.setAiEnabled(1);
            kf.setAiScope(defaultScope());
            kf.setDisabled(0);
            kfMapper.insert(kf);
        }
        syncKf(config, corpAccessToken, orgId, openKfId, callbackToken, kf);
        configMapper.update(null, new LambdaUpdateWrapper<WecomConfig>()
                .eq(WecomConfig::getId, config.getId())
                .set(WecomConfig::getLastSyncAt, LocalDateTime.now()));
        try {
            fillNicknames(config, corpAccessToken, orgId);
        } catch (Exception e) {
            log.debug("provider nickname refresh skipped: {}", e.getMessage());
        }
    }

    private WecomConfig firstConfig() {
        return configMapper.selectOne(new LambdaQueryWrapper<WecomConfig>()
                .eq(WecomConfig::getEnabled, 1).orderByAsc(WecomConfig::getId).last("limit 1"));
    }

    private String accessToken(WecomConfig config) {
        if (providerManaged(config)) {
            // 服务商代管：使用被授权企业独立的 access_token，不再用机构自营 Secret 换 token
            return providerTokenService.corpAccessTokenByOrg(config.getOrgId());
        }
        return token(config, effectiveSecret(config), "kf");
    }

    private String appToken(WecomConfig config) {
        if (providerManaged(config)) {
            return providerTokenService.corpAccessTokenByOrg(config.getOrgId());
        }
        String secret = notBlank(config.getAppSecret()) ? config.getAppSecret() : effectiveSecret(config);
        return token(config, secret, "app");
    }

    /** token 缓存 key：带上版本与凭据指纹，切换企业ID/Secret 或联合版↔独立版时不会串用旧 token */
    private String tokenCacheKey(WecomConfig config, String secret, String type) {
        String fingerprint = Integer.toHexString((safe(config.getCorpId()) + "|" + safe(secret)).hashCode());
        return config.getOrgId() + ":" + type + ":" + mode(config) + ":" + fingerprint;
    }

    private String token(WecomConfig config, String secret, String type) {
        String cacheKey = tokenCacheKey(config, secret, type);
        CachedToken cached = tokenCache.get(cacheKey);
        if (cached != null && cached.expireAt() > System.currentTimeMillis()) {
            return cached.token();
        }
        String url = API + "/gettoken?corpid=" + encode(config.getCorpId()) + "&corpsecret=" + encode(secret);
        JsonNode data = request(url, null);
        String token = data.path("access_token").asText("");
        if (!notBlank(token)) {
            log.warn("wecom gettoken returned no access_token type={} errcode={} errmsg={}",
                    type, data.path("errcode").asInt(0), data.path("errmsg").asText(""));
            throw new BizException(502, "企微 gettoken 未返回 access_token");
        }
        long expiresIn = data.path("expires_in").asLong(7200);
        tokenCache.put(cacheKey, new CachedToken(token, System.currentTimeMillis() + (expiresIn - 300) * 1000));
        return token;
    }

    private JsonNode callPost(String token, String path, ObjectNode body) {
        throttleApi();
        String url = API + path + "?access_token=" + encode(token);
        JsonNode data = request(url, body);
        int errcode = data.path("errcode").asInt(0);
        if (errcode != 0) {
            throw new BizException(502, friendlyError(errcode, data.path("errmsg").asText("")));
        }
        return data;
    }

    /** 全局限流：每个 1 秒窗口内最多发出固定数量的企微 POST 请求，突发时顺延等待 */
    private void throttleApi() {
        long wait = 0L;
        synchronized (apiRateLock) {
            long now = System.currentTimeMillis();
            if (now - apiWindowStart >= 1000) {
                apiWindowStart = now;
                apiWindowCount = 0;
            }
            if (apiWindowCount >= API_MAX_CALLS_PER_SECOND) {
                wait = Math.max(50L, 1000 - (now - apiWindowStart));
                apiWindowStart = now + wait;
                apiWindowCount = 0;
            }
            apiWindowCount++;
        }
        if (wait > 0) {
            sleepQuietly(wait);
        }
    }

    /** 失败重试：对企微限流（45009）与网络/网关类瞬时失败做最多 3 次指数退避重试 */
    private JsonNode callPostRetry(String token, String path, ObjectNode body) {
        int maxAttempts = 3;
        for (int attempt = 1; ; attempt++) {
            try {
                return callPost(token, path, body);
            } catch (BizException e) {
                String message = e.getMessage() == null ? "" : e.getMessage();
                boolean retryable = message.contains("45009") || message.contains("45011")
                        || message.contains("频率") || message.contains("企微接口请求失败")
                        || message.contains("timed out") || message.contains("429");
                if (attempt >= maxAttempts || !retryable) {
                    throw e;
                }
                log.warn("wecom api retry path={} attempt={} reason={}", path, attempt, message);
                sleepQuietly(400L * attempt + java.util.concurrent.ThreadLocalRandom.current().nextLong(0, 200));
            }
        }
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
                // 记录企微返回的 errcode / errmsg，便于定位配置、权限与 IP 白名单问题
                log.warn("wecom api error api={} errcode={} errmsg={}", apiPathOf(url), errcode, errmsg);
                throw new BizException(502, friendlyError(errcode, errmsg));
            }
            return data;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("wecom api request failed api={} error={}", apiPathOf(url), e.getMessage());
            throw new BizException(502, "企微接口请求失败：" + e.getMessage());
        }
    }

    /**
     * 只保留接口路径，避免把 access_token 写进日志
     */
    private String apiPathOf(String url) {
        int idx = url.indexOf("/cgi-bin");
        String path = idx < 0 ? url : url.substring(idx + 8);
        int query = path.indexOf('?');
        return query < 0 ? path : path.substring(0, query);
    }

    private String friendlyError(int errcode, String errmsg) {
        String ip = extractIp(errmsg);
        return switch (errcode) {
            case 60020 -> "企微拒绝了当前服务器 IP" + (ip.isBlank() ? "" : "（" + ip + "）")
                    + "。请到企微后台 → 应用管理 → 自建应用 → 企业可信IP，把该 IP 加入白名单后重试";
            case 48002, 60011 -> "应用没有调用微信客服接口的权限，请在应用详情中开通「微信客服」权限";
            case 48007 -> "当前 Secret 没有微信客服消息权限（48007）。请改用「应用管理 → 微信客服 → 开发配置」里的微信客服 Secret";
            case 95011 -> "微信客服当前在企业微信（联合版）中使用，但当前「应用 Secret」不是可用的微信客服 Secret（常见于填成独立版 kf.weixin.qq.com 的 Secret、自建应用 Secret，或两个 Secret 填反）。请到「企业微信管理后台 → 应用管理 → 微信客服 → 开发配置」复制「微信客服 Secret」填到「应用 Secret（微信客服 Secret）」；若确实改用独立版，需要到 kf.weixin.qq.com 完成「开始使用」切换并改用独立版凭证，不要两边同时启用";
            case 40001, 40014 -> "Secret 不正确或已被重置，请重新复制应用 Secret";
            case 40013 -> "CorpID 不正确，请检查企业ID";
            case 60021 -> "接口不在应用可见范围内，请检查应用「可见范围」是否包含该成员/部门";
            case 95012 -> "微信客服未在企业微信中启用（95012：not use in wecom）。请登录该机构的企业微信管理后台："
                    + "应用管理 → 微信客服，确认「在企业微信中使用微信客服」（联合版）处于开启状态；"
                    + "如果页面显示「开始使用」或此前关闭过微信客服，请重新开启（也可点关闭后再打开恢复联合版）；"
                    + "微信客服独立版（kf.weixin.qq.com）与联合版不要同时启用。";
            case 95003 -> "微信客服发送客服消息可接待客户咨询数限制（95003）：不是月度消息额度，需授权企业完成企业验证并绑定视频号，"
                    + "或换用已完成验证并绑定视频号的企业后再发送";
            case 95001 -> "微信客服回复条数达到限制（95001）：家长发来一条消息后，同一客服最多连续回复 5 条消息，等家长再回复一条消息后即可继续发送";
            case 95002 -> "已超过 48 小时可回复窗口（95002）：需家长再发一条消息后才能继续回复";
            case 95018 -> "当前会话状态不可由 AI 发送消息（可能已转人工或会话已结束）";
            case 95024, 95025 -> "微信客服接口限制（" + errcode + "）：请检查客服账号是否有效、企业授权是否正常，必要时重新授权后再试";
            default -> "企微接口错误 " + errcode + "：" + errmsg;
        };
    }

    private String extractIp(String errmsg) {
        if (errmsg == null) {
            return "";
        }
        int idx = errmsg.indexOf("from ip:");
        if (idx < 0) {
            return "";
        }
        String tail = errmsg.substring(idx + 8).trim();
        int end = 0;
        while (end < tail.length() && (Character.isDigit(tail.charAt(end)) || tail.charAt(end) == '.')) {
            end++;
        }
        return tail.substring(0, end);
    }

    private String contentOf(JsonNode msg, String type) {
        return switch (type) {
            case "text" -> msg.path("text").path("content").asText("");
            case "image" -> "[图片]";
            case "voice" -> "[语音]";
            case "video" -> "[视频]";
            case "file" -> "[文件] " + msg.path("file").path("filename").asText("");
            case "location" -> "[位置] " + msg.path("location").path("address").asText("");
            case "link" -> "[链接] " + msg.path("link").path("title").asText("");
            case "miniprogram" -> "[小程序] " + msg.path("miniprogram").path("title").asText("");
            default -> "[消息]";
        };
    }

    private String mask(String value) {
        if (value == null || value.length() <= 6) {
            return "******";
        }
        return value.substring(0, 3) + "****" + value.substring(value.length() - 4);
    }

    private String tail(String value) {
        if (value == null || value.length() < 6) {
            return value == null ? "" : value;
        }
        return value.substring(value.length() - 6);
    }

    private String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() > 480 ? value.substring(0, 480) : value;
    }

    /** 同一会话锁：自动回复与人工发送共用，保证同一家长会话消息顺序与不重复 */
    private Object conversationLock(Long orgId, String openKfId, String externalUserId) {
        String lockKey = orgId + ":" + (openKfId == null ? "" : openKfId) + ":" + externalUserId;
        return replyLocks[Math.floorMod(lockKey.hashCode(), replyLocks.length)];
    }

    /**
     * 拟人化延迟：首条根据家长消息长度 + 回复长度计算阅读思考时间，后续气泡按上一条回复长度模拟打字，
     * 叠加随机区间，避免秒回和机械感；范围分别限制在 0.7~2.8 秒与 0.4~2 秒。
     */
    private long humanDelayMs(String parentContext, String previousReply, String currentReply, boolean first) {
        java.util.concurrent.ThreadLocalRandom random = java.util.concurrent.ThreadLocalRandom.current();
        int parentLen = parentContext == null ? 0 : parentContext.trim().length();
        int prevLen = previousReply == null ? 0 : previousReply.trim().length();
        int replyLen = currentReply == null ? 0 : currentReply.trim().length();
        if (first) {
            long delay = 650L + Math.min(1400L, parentLen * 32L) + Math.min(700L, replyLen * 12L)
                    + random.nextLong(120, 480);
            return Math.max(700L, Math.min(2800L, delay));
        }
        long delay = 420L + Math.min(1100L, prevLen * 22L) + Math.min(400L, replyLen * 10L)
                + random.nextLong(80, 360);
        return Math.max(420L, Math.min(2000L, delay));
    }

    private void sleepQuietly(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** AI 自动回复命中风险词被丢弃时，生成转人工待办，提醒人工接手 */
    private void recordBlockedReplyHandoff(Long orgId, String externalUserId, String openKfId,
                                           WecomConversation conversation, String reply) {
        try {
            Lead lead = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                    .eq(Lead::getOrgId, orgId)
                    .eq(Lead::getExternalUserId, externalUserId)
                    .eq(Lead::getDeleted, 0)
                    .orderByDesc(Lead::getId)
                    .last("limit 1"));
            Long assignee = lead == null ? null : lead.getOwnerId();
            String brief = reply == null ? "" : (reply.length() > 120 ? reply.substring(0, 120) : reply);
            todoService.createIfAbsent(orgId, null, "AI_HANDOFF", "AI 风险词拦截：请人工跟进",
                    "AI 自动回复命中风险词已拦截，请人工查看会话后回复。原回复：" + brief,
                    "WECOM", conversation == null ? null : conversation.getId(), assignee,
                    LocalDateTime.now().plusHours(2));
            if (conversation != null) {
                appendConversationStage(conversation.getId(), "待人工", "风险拦截");
                if (standalone(config(orgId))) {
                    // 独立版：AI 回复被风险词拦截后暂停 AI，转平台坐席人工接手
                    platformHandoff(orgId, conversation, openKfId, externalUserId, lead,
                            "AI 自动回复命中风险词已拦截，请人工查看会话", "风险词拦截");
                }
            }
        } catch (Exception e) {
            log.warn("wecom blocked reply handoff todo failed: {}", e.getMessage());
        }
    }

    /** 人工发送命中风险词被拦截时，生成人工跟进待办，避免会话无人处理 */
    private void recordBlockedManualSend(Long orgId, String externalUserId, String openKfId, String content) {
        try {
            Lead lead = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                    .eq(Lead::getOrgId, orgId)
                    .eq(Lead::getExternalUserId, externalUserId)
                    .eq(Lead::getDeleted, 0)
                    .orderByDesc(Lead::getId)
                    .last("limit 1"));
            Long assignee = lead == null ? null : lead.getOwnerId();
            WecomConversation conversation = findConversation(orgId, externalUserId, openKfId);
            String brief = content == null ? "" : (content.length() > 120 ? content.substring(0, 120) : content);
            todoService.createIfAbsent(orgId, null, "AI_HANDOFF", "风险词拦截：人工发送被阻止",
                    "人工拟发送内容命中风险词已拦截，请改为合规表述后再发送。原内容：" + brief,
                    "WECOM", conversation == null ? null : conversation.getId(), assignee,
                    LocalDateTime.now().plusHours(2));
        } catch (Exception e) {
            log.warn("wecom blocked manual send todo failed: {}", e.getMessage());
        }
    }

    private boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    /** 策略里的开关值：兼容 JSON 布尔、字符串与数字，缺省按关闭处理 */
    private boolean flag(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value == null) {
            return false;
        }
        String text = String.valueOf(value).trim();
        return "true".equalsIgnoreCase(text) || "1".equals(text);
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }

    private String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }
}
