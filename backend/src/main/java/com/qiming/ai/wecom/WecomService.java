package com.qiming.ai.wecom;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.qiming.ai.common.BizException;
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
import com.qiming.ai.mapper.WecomKfMapper;
import com.qiming.ai.mapper.WecomMessageMapper;
import com.qiming.ai.service.SettingService;
import com.qiming.ai.service.ShopService;
import com.qiming.ai.service.TrialInviteService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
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

    /** 会话状态：待回复 / AI 已回 / 已回复 */
    public static final String REPLY_PENDING = "PENDING";
    public static final String REPLY_AI = "AI_REPLIED";
    public static final String REPLY_DONE = "REPLIED";

    private final WecomConfigMapper configMapper;
    private final WecomConversationMapper conversationMapper;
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
    private final ShopService shopService;
    private final TrialInviteService trialInviteService;
    private final WecomAiLinkMapper aiLinkMapper;
    private final SysUserMapper userMapper;
    private final MaterialMapper materialMapper;
    private final SettingService settingService;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final Map<String, CachedToken> tokenCache = new ConcurrentHashMap<>();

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

    public Map<String, Object> configView(Long orgId, String callbackUrl) {
        WecomConfig config = config(orgId);
        Map<String, Object> view = new LinkedHashMap<>();
        boolean configured = config != null && notBlank(config.getCorpId()) && notBlank(config.getSecret());
        view.put("configured", configured);
        view.put("corpId", config == null ? "" : safe(config.getCorpId()));
        view.put("secret", config == null || config.getSecret() == null ? "" : mask(config.getSecret()));
        view.put("appSecret", config == null || config.getAppSecret() == null ? "" : mask(config.getAppSecret()));
        view.put("openKfId", config == null ? "" : safe(config.getOpenKfId()));
        view.put("token", config == null ? "" : safe(config.getToken()));
        view.put("encodingAesKey", config == null || config.getEncodingAesKey() == null
                ? "" : mask(config.getEncodingAesKey()));
        view.put("agentId", config == null ? "" : safe(config.getAgentId()));
        view.put("callbackUrl", callbackUrl);
        view.put("callbackReady", config != null && notBlank(config.getToken())
                && notBlank(config.getEncodingAesKey()));
        view.put("lastSyncAt", config == null ? null : config.getLastSyncAt());
        view.put("chatReady", config != null && notBlank(config.getOpenKfId()));
        view.put("autoReply", config == null ? 1 : (config.getAutoReply() == null ? 1 : config.getAutoReply()));
        view.put("autoReplyPrompt", config == null ? "" : safe(config.getAutoReplyPrompt()));
        view.put("autoReplyMax", config == null || config.getAutoReplyMax() == null ? 15 : config.getAutoReplyMax());
        view.put("welcomeMessage", config == null ? "" : safe(config.getWelcomeMessage()));
        view.put("kfList", kfViews(orgId));
        return view;
    }

    /**
     * 客服消息通道是否就绪：提醒降级链判断用，不抛异常，未配置时交给下一个通道
     */
    public boolean chatReady(Long orgId) {
        WecomConfig config = config(orgId);
        return config != null && notBlank(config.getCorpId()) && notBlank(config.getSecret())
                && notBlank(config.getOpenKfId());
    }

    public List<Map<String, Object>> kfViews(Long orgId) {
        List<WecomKf> list = kfMapper.selectList(new LambdaQueryWrapper<WecomKf>()
                .eq(WecomKf::getOrgId, orgId).orderByAsc(WecomKf::getId));
        return list.stream().map(kf -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("openKfId", kf.getOpenKfId());
            view.put("name", notBlank(kf.getName()) ? kf.getName() : kf.getOpenKfId());
            view.put("lastSyncAt", kf.getLastSyncAt());
            view.put("aiEnabled", kf.getAiEnabled() == null ? 1 : kf.getAiEnabled());
            view.put("aiPrompt", safe(kf.getAiPrompt()));
            view.put("aiMax", kf.getAiMax());
            view.put("aiScope", notBlank(kf.getAiScope()) ? kf.getAiScope() : defaultScope());
            view.put("aiConfig", aiPolicy(kf));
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
        WecomConfig config = requireConfig(orgId);
        String token = accessToken(config);
        ObjectNode body = objectMapper.createObjectNode();
        body.put("open_kfid", openKfId);
        body.put("offset", 0);
        body.put("limit", 100);
        JsonNode data;
        try {
            data = callPost(token, "/kf/servicer/list", body);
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
            Map<String, Object> view = new LinkedHashMap<>();
            String userId = node.path("userid").asText();
            view.put("userId", userId);
            view.put("status", node.path("status").asInt(0));
            view.put("name", memberName(token, userId));
            list.add(view);
        }
        return list;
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
        String token = accessToken(config);
        ObjectNode body = objectMapper.createObjectNode();
        body.put("open_kfid", openKfId);
        body.put("external_userid", externalUserId);
        body.put("service_state", 3);
        body.put("servicer_userid", servicerUserId);
        callPost(token, "/kf/service_state/trans", body);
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
        String corpId = Objects.toString(body.get("corpId"), "").trim();
        if (!corpId.isEmpty()) {
            config.setCorpId(corpId);
        }
        String secret = Objects.toString(body.get("secret"), "").trim();
        if (!secret.isEmpty() && !secret.contains("****")) {
            config.setSecret(secret);
        }
        String openKfId = Objects.toString(body.get("openKfId"), "").trim();
        if (!openKfId.isEmpty()) {
            config.setOpenKfId(openKfId);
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
        if (body.get("welcomeMessage") != null) {
            config.setWelcomeMessage(Objects.toString(body.get("welcomeMessage")));
        }
        if (isNew) {
            configMapper.insert(config);
        } else {
            configMapper.updateById(config);
        }
        tokenCache.remove(config.getOrgId() + ":kf");
        tokenCache.remove(config.getOrgId() + ":app");
        return configView(orgId, "");
    }

    public Map<String, Object> test(Long orgId) {
        WecomConfig config = requireConfig(orgId);
        String token = accessToken(config);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tokenOk", true);
        result.put("expiresIn", tokenCache.get(orgId + ":kf") == null ? 7200
                : Math.max(0, (tokenCache.get(orgId + ":kf").expireAt() - System.currentTimeMillis()) / 1000));

        JsonNode accounts = callPost(token, "/kf/account/list", objectMapper.createObjectNode()
                .put("offset", 0).put("limit", 100));
        List<String> kfIds = new ArrayList<>();
        accounts.path("account_list").forEach(node -> kfIds.add(node.path("open_kfid").asText()));
        result.put("kfAccounts", kfIds);
        result.put("kfIdOk", notBlank(config.getOpenKfId()) && kfIds.contains(config.getOpenKfId()));
        return result;
    }

    public List<Map<String, Object>> conversations(Long orgId) {
        WecomConfig config = config(orgId);
        if (config != null && notBlank(config.getCorpId()) && notBlank(config.getSecret())) {
            try {
                fillNicknames(config, accessToken(config), orgId);
            } catch (Exception e) {
                log.debug("nickname refresh skipped: {}", e.getMessage());
            }
        }
        // 招生顾问只看自己负责的客户（以及未分配的新客户），校长 / 平台管理员看全部
        Set<String> visible = scopeService.visibleWecomExternalUserIds();
        List<WecomConversation> list = conversationMapper.selectList(new LambdaQueryWrapper<WecomConversation>()
                        .eq(WecomConversation::getOrgId, orgId)
                        .isNotNull(WecomConversation::getExternalUserId)
                        .ne(WecomConversation::getExternalUserId, "")
                        .orderByDesc(WecomConversation::getLastMessageTime).last("limit 100")).stream()
                .filter(conversation -> visible == null || visible.contains(conversation.getExternalUserId()))
                .toList();
        // 同一客户可能因不同客服账号留下多条会话：按 externalUserId 合并成一条，取全部客服号里最新的那条消息，
        // 避免列表里同一家长出现两三次；未读不再累加，改为按当前登录人的已读水位实时计算
        Map<String, List<WecomConversation>> grouped = list.stream()
                .collect(Collectors.groupingBy(WecomConversation::getExternalUserId,
                        LinkedHashMap::new, Collectors.toList()));
        list = grouped.values().stream().map(group -> group.stream()
                        .max(Comparator.comparing(c -> c.getLastMessageTime() == null
                                ? LocalDateTime.MIN : c.getLastMessageTime()))
                        .orElse(group.get(0)))
                .sorted(Comparator.comparing((WecomConversation c) -> c.getLastMessageTime() == null
                        ? LocalDateTime.MIN : c.getLastMessageTime()).reversed()).toList();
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
        Map<String, Integer> unread = readService.unreadByCustomer(orgId, UserContext.userId(), externalIds);
        return list.stream().map(c -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", c.getId());
            view.put("externalUserId", c.getExternalUserId());
            view.put("openKfId", c.getOpenKfId());
            view.put("kfName", notBlank(c.getOpenKfId()) ? kfName(c.getOpenKfId()) : "未知客服");
            view.put("nickname", notBlank(c.getNickname()) ? c.getNickname() : "微信客户 " + tail(c.getExternalUserId()));
            view.put("lastMessage", c.getLastMessage());
            view.put("lastMessageTime", c.getLastMessageTime());
            view.put("unread", unread.getOrDefault(c.getExternalUserId(), 0));
            view.put("replyStatus", c.getReplyStatus());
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

    public List<WecomMessage> messages(Long orgId, String externalUserId, String openKfId) {
        return messages(orgId, externalUserId, openKfId, null);
    }

    /**
     * 会话消息：默认返回最新的 200 条并按时间正序，长会话打开就能看到最新一条；
     * 需要往前翻历史时把当前最早一条的 id 作为 beforeId 再取一页。
     * 同一客户可能由多个客服号接待（kf_demo_1 / kf_demo_2），这里按 externalUserId 合并返回全部客服号的消息，
     * openKfId 参数仅为兼容旧前端保留，不再参与过滤，否则会只看到其中一个客服号的历史。
     */
    public List<WecomMessage> messages(Long orgId, String externalUserId, String openKfId, Long beforeId) {
        LambdaQueryWrapper<WecomMessage> query = new LambdaQueryWrapper<WecomMessage>()
                .eq(WecomMessage::getOrgId, orgId)
                .eq(WecomMessage::getExternalUserId, externalUserId);
        if (beforeId != null && beforeId > 0) {
            query.lt(WecomMessage::getId, beforeId);
        }
        List<WecomMessage> list = messageMapper.selectList(
                query.orderByDesc(WecomMessage::getId).last("limit 200"));
        Collections.reverse(list);
        return list;
    }

    public Map<String, Object> syncAll(Long orgId) {
        WecomConfig config = requireChatConfig(orgId);
        String token = accessToken(config);
        refreshKfAccounts(config, token, orgId);
        List<WecomKf> kfs = kfMapper.selectList(new LambdaQueryWrapper<WecomKf>()
                .eq(WecomKf::getOrgId, orgId));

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
                    errors.add(kfName(kf.getOpenKfId()) + "：" + outcome.error());
                }
                // 消息多于一页时继续拉，否则历史里的「进入会话」事件会漏掉，扫码线索统计不上
                int extraPages = 0;
                while (outcome.hasMore() && extraPages < 4) {
                    outcome = syncKf(config, token, orgId, kf.getOpenKfId(), null, kf);
                    saved += outcome.saved();
                    replied += outcome.replied();
                    failed += outcome.failed();
                    if (outcome.error() != null) {
                        errors.add(kfName(kf.getOpenKfId()) + "：" + outcome.error());
                    }
                    extraPages++;
                }
            } catch (BizException e) {
                errors.add(kfName(kf.getOpenKfId()) + "：" + e.getMessage());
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

    private void sendWelcome(WecomConfig config, String token, Long orgId, String openKfId,
                             String externalUserId, String welcomeCode) {
        if (config.getWelcomeMessage() == null || config.getWelcomeMessage().isBlank()) {
            return;
        }
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("code", welcomeCode);
            body.put("msgtype", "text");
            body.putObject("text").put("content", config.getWelcomeMessage());
            JsonNode data = callPost(token, "/kf/send_msg_on_event", body);
            WecomMessage message = new WecomMessage();
            message.setOrgId(orgId);
            message.setExternalUserId(externalUserId);
            message.setOpenKfId(openKfId);
            message.setDirection("OUT");
            message.setMsgType("text");
            message.setContent(config.getWelcomeMessage());
            String msgId = data.path("msgid").asText("");
            message.setMsgId(msgId.isBlank() ? "welcome-" + UUID.randomUUID() : msgId);
            message.setAutoReply(1);
            message.setSendTime(LocalDateTime.now());
            message.setCreatedAt(LocalDateTime.now());
            messageMapper.insert(message);
            touchConversation(orgId, externalUserId, openKfId, config.getWelcomeMessage(),
                    message.getSendTime(), false);
        } catch (Exception e) {
            log.warn("wecom welcome message failed: {}", e.getMessage());
        }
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
        ObjectNode body = objectMapper.createObjectNode();
        body.put("limit", 1000);
        body.put("voice_format", 0);
        body.put("open_kfid", openKfId);
        if (notBlank(callbackToken)) {
            body.put("token", callbackToken);
        } else if (kf != null && notBlank(kf.getSyncCursor())) {
            body.put("cursor", kf.getSyncCursor());
        }

        JsonNode data = callPost(token, "/kf/sync_msg", body);
        int saved = 0;
        Set<String> incomingUsers = new LinkedHashSet<>();
        for (JsonNode msg : data.path("msg_list")) {
            String msgId = msg.path("msgid").asText();
            String externalUserId = msg.path("external_userid").asText();
            String type = msg.path("msgtype").asText("text");
            // 进入会话事件可能没有 msgid，必须在消息去重之前处理，否则扫码进来永远建不了线索
            if ("event".equals(type)) {
                if (!notBlank(externalUserId)) {
                    continue;
                }
                String eventType = msg.path("event").path("event_type").asText("");
                String welcomeCode = msg.path("event").path("welcome_code").asText("");
                if ("enter_session".equals(eventType)) {
                    String sceneParam = msg.path("event").path("scene_param").asText("");
                    log.info("wecom enter_session org={} external={} scene={}", orgId, externalUserId, sceneParam);
                    attributeChannel(orgId, externalUserId, sceneParam);
                    if (notBlank(welcomeCode)) {
                        sendWelcome(config, token, orgId, openKfId, externalUserId, welcomeCode);
                    }
                }
                if ("msg_send_fail".equals(eventType)) {
                    log.warn("wecom msg_send_fail event for {}", externalUserId);
                }
                continue;
            }
            if (msgId.isBlank() || exists(msgId)) {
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
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode node : data.path("account_list")) {
            String openKfId = node.path("open_kfid").asText();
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
                kf.setOpenKfId(openKfId);
                kf.setName(name);
                kfMapper.insert(kf);
            } else if (notBlank(name) && !name.equals(kf.getName())) {
                kf.setName(name);
                kfMapper.updateById(kf);
            }
        }
        if (notBlank(config.getOpenKfId()) && !seen.contains(config.getOpenKfId())) {
            WecomKf kf = kfMapper.selectOne(new LambdaQueryWrapper<WecomKf>()
                    .eq(WecomKf::getOrgId, orgId).eq(WecomKf::getOpenKfId, config.getOpenKfId()).last("limit 1"));
            if (kf == null) {
                kf = new WecomKf();
                kf.setOrgId(orgId);
                kf.setOpenKfId(config.getOpenKfId());
                kf.setName("默认客服");
                kfMapper.insert(kf);
            }
        }
    }

    /**
     * 对一个待回复会话执行 AI 自动接待，返回是否成功发出
     */
    private boolean autoReply(WecomConfig config, String token, Long orgId,
                              String openKfId, String externalUserId) {
        WecomConversation conversation = findConversation(orgId, externalUserId, openKfId);
        if (conversation == null) {
            return false;
        }
        if (!REPLY_PENDING.equals(conversation.getReplyStatus())) {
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
        int max = kf != null && kf.getAiMax() != null && kf.getAiMax() > 0
                ? kf.getAiMax()
                : (config.getAutoReplyMax() == null ? 15 : config.getAutoReplyMax());
        long todayCount = messageMapper.selectCount(new LambdaQueryWrapper<WecomMessage>()
                .eq(WecomMessage::getOrgId, orgId)
                .eq(WecomMessage::getExternalUserId, externalUserId)
                .eq(WecomMessage::getDirection, "OUT")
                .eq(WecomMessage::getAutoReply, 1)
                .ge(WecomMessage::getSendTime, LocalDate.now().atStartOfDay()));
        if (todayCount >= max) {
            log.info("auto reply skipped, daily cap {} reached for {}", max, externalUserId);
            return false;
        }

        List<WecomMessage> history = messages(orgId, externalUserId, openKfId);
        List<String> lines = history.stream()
                .map(m -> ("IN".equals(m.getDirection()) ? "家长：" : "机构：") + m.getContent())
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
        // 1. 命中转人工关键词：不做 AI 发挥，直接安抚并交给人工
        if (hitKeyword(lastParent, stringList(policy.get("handoffKeywords")))) {
            String reply = safeText(policy.get("handoffReply"), "收到，我请人工老师马上为您跟进，请稍等～");
            boolean sent = deliverAutoReply(config, token, orgId, openKfId, externalUserId, conversation, List.of(reply));
            if (sent) {
                String brief = lastParent.length() > 300 ? lastParent.substring(0, 300) : lastParent;
                Lead boundLead = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                        .eq(Lead::getOrgId, orgId)
                        .eq(Lead::getExternalUserId, externalUserId)
                        .eq(Lead::getDeleted, 0)
                        .orderByDesc(Lead::getId)
                        .last("limit 1"));
                Long assignee = boundLead == null ? null : boundLead.getOwnerId();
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
            return deliverAutoReply(config, token, orgId, openKfId, externalUserId, conversation, List.of(off));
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
        boolean sent = deliverAutoReply(config, token, orgId, openKfId, externalUserId, conversation, replies);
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
                        policy, lastParent, recentParents, generated);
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

    private boolean deliverAutoReply(WecomConfig config, String token, Long orgId, String openKfId,
                                     String externalUserId, WecomConversation conversation, List<String> replies) {
        boolean sent = false;
        for (String reply : replies) {
            if (!notBlank(reply)) {
                continue;
            }
            // AI 自动回复也要过风险词，命中 BLOCK 直接丢弃这条，避免违规表述自动发出去
            if (qualityService.isBlocked(orgId, reply)) {
                log.warn("wecom auto reply blocked by risk word, org={} external={}", orgId, externalUserId);
                continue;
            }
            ObjectNode body = objectMapper.createObjectNode();
            body.put("touser", externalUserId);
            body.put("open_kfid", notBlank(openKfId) ? openKfId : config.getOpenKfId());
            body.put("msgtype", "text");
            body.putObject("text").put("content", reply);
            JsonNode data = callPost(token, "/kf/send_msg", body);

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
            message.setSendTime(LocalDateTime.now());
            message.setCreatedAt(LocalDateTime.now());
            messageMapper.insert(message);
            touchConversation(orgId, externalUserId, openKfId, reply, message.getSendTime(), false);
            sent = true;
            try {
                Thread.sleep(320);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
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
                               com.qiming.ai.ai.AiService.WecomReply generated) {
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
        if (linkFrequencyBlocked(orgId, externalUserId, lastParent, policy)) {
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
            // 发送链接前的引导文案，走同一套风险词拦截
            if (notBlank(prefix) && !qualityService.isBlocked(orgId, prefix)) {
                deliverAutoReply(config, token, orgId, openKfId, externalUserId, conversation, List.of(prefix));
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
                            payload.title(), payload.desc(), payload.url());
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

    /** 频控：同会话 24h/7d/30d 上限 + 机构日上限；家长明确索要时允许一次 60 分钟重发 */
    private boolean linkFrequencyBlocked(Long orgId, String externalUserId, String lastParent,
                                         Map<String, Object> policy) {
        LocalDateTime now = LocalDateTime.now();
        int cooldown = clampInt(policy.get("aiLinkCooldownHours"), 24, 1, 168);
        long inCooldown = countSentBatches(orgId, externalUserId, now.minusHours(cooldown));
        if (inCooldown > 0) {
            if (!AiLinkIntent.resendRequested(lastParent)) {
                return true;
            }
            return countSentBatches(orgId, externalUserId, now.minusMinutes(60)) > 0;
        }
        if (countSentBatches(orgId, externalUserId, now.minusDays(7))
                >= clampInt(policy.get("aiLinkMaxPer7Days"), 2, 1, 5)) {
            return true;
        }
        if (countSentBatches(orgId, externalUserId, now.minusDays(30))
                >= clampInt(policy.get("aiLinkMaxPer30Days"), 3, 1, 10)) {
            return true;
        }
        long orgToday = countSentBatches(orgId, null, LocalDate.now().atStartOfDay());
        int dailyLimit = clampInt(policy.get("aiLinkOrgDailyLimit"), 50, 1, 200);
        if (orgToday >= dailyLimit) {
            log.warn("wecom ai link org daily cap reached org={} limit={}", orgId, dailyLimit);
            return true;
        }
        return false;
    }

    /** 按发送批次计数：BOTH 一次发两条链接共用 sent_at，频控只算 1 次 */
    private long countSentBatches(Long orgId, String externalUserId, LocalDateTime since) {
        LambdaQueryWrapper<WecomAiLink> query = new LambdaQueryWrapper<WecomAiLink>()
                .select(WecomAiLink::getSentAt)
                .eq(WecomAiLink::getOrgId, orgId)
                .in(WecomAiLink::getStatus, WecomAiLink.STATUS_SENT,
                        WecomAiLink.STATUS_CLICKED, WecomAiLink.STATUS_BOOKED)
                .ge(WecomAiLink::getSentAt, since);
        if (notBlank(externalUserId)) {
            query.eq(WecomAiLink::getExternalUserId, externalUserId);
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
                                    String title, String desc, String url) {
        if (qualityService.isBlocked(orgId, title + desc)) {
            log.warn("wecom ai link blocked by risk word org={} external={}", orgId, externalUserId);
            return false;
        }
        ObjectNode body = objectMapper.createObjectNode();
        body.put("touser", externalUserId);
        body.put("open_kfid", notBlank(openKfId) ? openKfId : config.getOpenKfId());
        body.put("msgtype", "link");
        ObjectNode link = body.putObject("link");
        link.put("title", title);
        link.put("desc", desc);
        link.put("url", url);
        link.put("pic_url", "");
        JsonNode data = callPost(token, "/kf/send_msg", body);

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
        String scopeText = scopeOverride != null
                ? scopeOverride
                : kf != null && notBlank(kf.getAiScope()) ? kf.getAiScope() : defaultScope();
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
        // 报名链接由系统卡片下发：先告诉模型可以承诺发链接，避免它回答「没有链接」或自行编造网址
        if (flag(policy.get("aiLinkEnabled"))) {
            sb.append("家长索要报名或试听链接时，直接告诉他马上把报名链接发过去；")
                    .append("真实链接由系统在回复后自动附上，不要编造网址，也不要说没有链接。");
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

    private boolean isForbidden(BizException e) {
        String message = e.getMessage() == null ? "" : e.getMessage();
        return message.contains("48002") || message.contains("没有调用微信客服接口的权限");
    }

    private String kfName(String openKfId) {
        WecomKf kf = kfMapper.selectOne(new LambdaQueryWrapper<WecomKf>()
                .eq(WecomKf::getOpenKfId, openKfId).last("limit 1"));
        return kf == null || !notBlank(kf.getName()) ? openKfId : kf.getName();
    }

    @Transactional
    public WecomMessage send(Long orgId, String externalUserId, String content, String openKfId) {
        if (!notBlank(externalUserId) || !notBlank(content)) {
            throw new BizException("请选择会话并输入内容");
        }
        // 人工发送前拦截违规表述，保证发出去的每一条都合规
        qualityService.blockIfRisky(orgId, content);
        WecomConfig config = requireChatConfig(orgId);
        String token = accessToken(config);
        WecomConversation conversation = findConversation(orgId, externalUserId, openKfId);
        String kfId = notBlank(openKfId) ? openKfId
                : (conversation != null && notBlank(conversation.getOpenKfId())
                ? conversation.getOpenKfId() : config.getOpenKfId());
        if (notBlank(kfId) && !kfId.equals(openKfId)) {
            conversation = findConversation(orgId, externalUserId, kfId);
        }

        ObjectNode body = objectMapper.createObjectNode();
        body.put("touser", externalUserId);
        body.put("open_kfid", kfId);
        body.put("msgtype", "text");
        body.putObject("text").put("content", content);

        JsonNode data = callPost(token, "/kf/send_msg", body);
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
        JsonNode data = callPost(token, "/kf/send_msg", body);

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
            throw new BizException("企业微信回调未配置 Token / EncodingAESKey");
        }
        if (!notBlank(echostr)) {
            return "ok";
        }
        if (!WecomCrypto.verify(config.getToken(), timestamp, nonce, echostr, signature)) {
            throw new BizException(403, "回调签名校验失败");
        }
        return WecomCrypto.decrypt(config.getEncodingAesKey(), echostr);
    }

    private WecomConfig resolveCallbackConfig(Long orgId, String signature, String timestamp,
                                              String nonce, String encrypt) {
        if (orgId != null) {
            WecomConfig config = config(orgId);
            return config == null ? null : config;
        }
        List<WecomConfig> all = configMapper.selectList(new LambdaQueryWrapper<WecomConfig>()
                .eq(WecomConfig::getEnabled, 1).orderByAsc(WecomConfig::getId));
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
        String encrypt = WecomCrypto.extract(xml, "Encrypt");
        if (!notBlank(encrypt)) {
            return "success";
        }
        WecomConfig config = resolveCallbackConfig(orgId, signature, timestamp, nonce, encrypt);
        if (config == null) {
            log.warn("wecom callback cannot resolve tenant, signature={}", signature);
            return "success";
        }
        if (notBlank(config.getToken()) && !WecomCrypto.verify(config.getToken(), timestamp, nonce, encrypt, signature)) {
            log.warn("wecom callback signature mismatch");
            return "success";
        }
        String plain = WecomCrypto.decrypt(config.getEncodingAesKey(), encrypt);
        String receiveId = WecomCrypto.receiveId(config.getEncodingAesKey(), encrypt);
        if (notBlank(config.getCorpId()) && notBlank(receiveId) && !receiveId.equals(config.getCorpId())) {
            log.warn("wecom callback receiveId mismatch: {}", receiveId);
        }
        String event = WecomCrypto.extract(plain, "Event");
        if ("kf_msg_or_event".equalsIgnoreCase(event)) {
            String callbackToken = WecomCrypto.extract(plain, "Token");
            String openKfId = WecomCrypto.extract(plain, "OpenKfId");
            Long tenantId = config.getOrgId();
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
        }
        return "success";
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
        if (conversation == null) {
            conversation = new WecomConversation();
            conversation.setOrgId(orgId);
            conversation.setExternalUserId(externalUserId);
            conversation.setOpenKfId(openKfId);
            conversation.setCreatedAt(LocalDateTime.now());
            conversation.setLastMessage(truncate(content));
            conversation.setLastMessageTime(time);
            conversation.setReplyStatus(incoming ? REPLY_PENDING : REPLY_DONE);
            conversationMapper.insert(conversation);
            return;
        }
        conversation.setLastMessage(truncate(content));
        conversation.setLastMessageTime(time);
        if (notBlank(openKfId)) {
            conversation.setOpenKfId(openKfId);
        }
        // 会话状态只表达「谁该回」：家长发来即待回复，任何出站消息（人工或 AI）转为已回复
        conversation.setReplyStatus(incoming ? REPLY_PENDING : REPLY_DONE);
        conversationMapper.updateById(conversation);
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

    private boolean exists(String msgId) {
        return messageMapper.selectCount(new LambdaQueryWrapper<WecomMessage>()
                .eq(WecomMessage::getMsgId, msgId)) > 0;
    }

    private WecomConfig requireConfig(Long orgId) {
        WecomConfig config = config(orgId);
        if (config == null || !notBlank(config.getCorpId()) || !notBlank(config.getSecret())) {
            throw new BizException("尚未配置企业微信：请填写 CorpID 与应用 Secret");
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

    private WecomConfig firstConfig() {
        return configMapper.selectOne(new LambdaQueryWrapper<WecomConfig>()
                .eq(WecomConfig::getEnabled, 1).orderByAsc(WecomConfig::getId).last("limit 1"));
    }

    private String accessToken(WecomConfig config) {
        return token(config, config.getSecret(), "kf");
    }

    private String appToken(WecomConfig config) {
        String secret = notBlank(config.getAppSecret()) ? config.getAppSecret() : config.getSecret();
        return token(config, secret, "app");
    }

    private String token(WecomConfig config, String secret, String type) {
        String cacheKey = config.getOrgId() + ":" + type;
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
        String url = API + path + "?access_token=" + encode(token);
        JsonNode data = request(url, body);
        int errcode = data.path("errcode").asInt(0);
        if (errcode != 0) {
            throw new BizException(502, friendlyError(errcode, data.path("errmsg").asText("")));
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
            case 40001, 40014 -> "Secret 不正确或已被重置，请重新复制应用 Secret";
            case 40013 -> "CorpID 不正确，请检查企业ID";
            case 60021 -> "接口不在应用可见范围内，请检查应用「可见范围」是否包含该成员/部门";
            case 95012 -> "当前服务器 IP 未被微信客服接口放行（95012）。请把服务器出口 IP " + (ip.isBlank() ? "" : ip + " ")
                    + "同时加入「企业可信IP」和「微信客服 → 开发配置」的可信 IP 名单";
            case 95003 -> "微信客服本月发送消息额度已用完（95003）。请在企微后台「应用管理 → 微信客服」查看剩余额度，"
                    + "免费额度按企业每月重置，或购买消息额度后即可继续发送";
            case 95001 -> "微信客服账号状态异常（95001），请确认客服账号已启用且未删除";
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
