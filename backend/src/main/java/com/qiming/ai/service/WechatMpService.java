package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.entity.SysWechatMpConfig;
import com.qiming.ai.entity.SysWechatMpLog;
import com.qiming.ai.mapper.SysWechatMpConfigMapper;
import com.qiming.ai.mapper.SysWechatMpLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 微信服务号（公众号）模板消息：上课提醒、课评、满意度调查都能推到家长微信。
 * 没有配置公众号凭据时不报错，而是把原因返回给前端提示。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WechatMpService {

    private static final String TOKEN_URL = "https://api.weixin.qq.com/cgi-bin/token";
    private static final String SEND_URL = "https://api.weixin.qq.com/cgi-bin/message/template/send";
    private static final String SEND_CUSTOM_URL = "https://api.weixin.qq.com/cgi-bin/message/custom/send";
    private static final String SNS_ACCESS_TOKEN_URL = "https://api.weixin.qq.com/sns/oauth2/access_token";

    private final SysWechatMpConfigMapper configMapper;
    private final SysWechatMpLogMapper logMapper;
    private final com.qiming.ai.mapper.OrgMapper orgMapper;
    private final com.qiming.ai.auth.LoginLinkSigner loginLinkSigner;
    private final ObjectMapper objectMapper;

    @org.springframework.beans.factory.annotation.Value("${qiming.public-base-url:https://www.doudouteng.com/qiming}")
    private String publicBaseUrl;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .build();
    private final Map<Long, CachedToken> tokenCache = new ConcurrentHashMap<>();

    private record CachedToken(String token, long expireAt) {
    }

    public SysWechatMpConfig config(Long orgId) {
        return configMapper.selectOne(new LambdaQueryWrapper<SysWechatMpConfig>()
                .eq(SysWechatMpConfig::getOrgId, orgId).last("limit 1"));
    }

    /** 对外访问基址，用于拼接网页授权回调与家长端链接 */
    public String baseUrl() {
        String base = publicBaseUrl == null ? "" : publicBaseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base;
    }

    /** 微信 OAuth 返回身份：公众号 openid 与开放平台网站应用 openid 不同，unionid 用于跨应用识别同一微信 */
    public record OAuthIdentity(String openId, String unionId) {
    }

    /**
     * 微信网页授权 / 网站应用扫码 code 换 openid + unionid
     */
    public OAuthIdentity oauthIdentity(String appId, String appSecret, String code) {
        if (!notBlank(appId) || !notBlank(appSecret)) {
            throw new BizException("微信登录应用凭据未配置完整（appId / appSecret）");
        }
        if (!notBlank(code)) {
            throw new BizException("微信授权码为空，请重新发起授权");
        }
        String url = SNS_ACCESS_TOKEN_URL + "?appid=" + encode(appId)
                + "&secret=" + encode(appSecret)
                + "&code=" + encode(code)
                + "&grant_type=authorization_code";
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url)).timeout(Duration.ofSeconds(10)).GET().build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode node = objectMapper.readTree(response.body());
            String openid = node.path("openid").asText("");
            if (openid.isBlank()) {
                throw new BizException("微信授权失败："
                        + node.path("errmsg").asText("请检查微信网页授权域名与 appId / appSecret"));
            }
            return new OAuthIdentity(openid, node.path("unionid").asText(""));
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("连接微信服务器失败：" + e.getMessage());
        }
    }

    /**
     * 公众号网页授权 code 换 openid（snsapi_base，静默授权）
     */
    public String oauthOpenid(Long orgId, String code) {
        SysWechatMpConfig config = config(orgId);
        if (config == null || !notBlank(config.getAppId()) || !notBlank(config.getAppSecret())) {
            throw new BizException("还没有配置微信公众号，请先在「家校触达」里填写 appId 与 appSecret");
        }
        return oauthIdentity(config.getAppId(), config.getAppSecret(), code).openId();
    }

    public Map<String, Object> view(Long orgId) {
        SysWechatMpConfig config = config(orgId);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("configured", config != null && notBlank(config.getAppId()) && notBlank(config.getAppSecret()));
        view.put("appId", config == null ? "" : nvl(config.getAppId()));
        // 密钥只回显后 4 位，避免被前端原样带走
        String secret = config == null ? "" : nvl(config.getAppSecret());
        view.put("appSecretMasked", secret.length() <= 4 ? (secret.isEmpty() ? "" : "****")
                : "****" + secret.substring(secret.length() - 4));
        view.put("enabled", config != null && config.getEnabled() != null && config.getEnabled() == 1);
        view.put("lessonTemplateId", config == null ? "" : nvl(config.getLessonTemplateId()));
        view.put("feedbackTemplateId", config == null ? "" : nvl(config.getFeedbackTemplateId()));
        view.put("surveyTemplateId", config == null ? "" : nvl(config.getSurveyTemplateId()));
        view.put("testOpenid", config == null ? "" : nvl(config.getTestOpenid()));
        view.put("mpType", config == null ? "SERVICE" : nvl(config.getMpType(), "SERVICE"));
        view.put("kfFallback", config != null && config.getKfFallback() != null && config.getKfFallback() == 1);
        view.put("smsEnabled", config != null && config.getSmsEnabled() != null && config.getSmsEnabled() == 1);
        view.put("smsProvider", config == null ? "ALIYUN" : nvl(config.getSmsProvider(), "ALIYUN"));
        view.put("smsAccessKey", config == null ? "" : nvl(config.getSmsAccessKey()));
        String smsSecret = config == null ? "" : nvl(config.getSmsAccessSecret());
        view.put("smsAccessSecretMasked", smsSecret.length() <= 4 ? (smsSecret.isEmpty() ? "" : "****")
                : "****" + smsSecret.substring(smsSecret.length() - 4));
        view.put("smsSignName", config == null ? "" : nvl(config.getSmsSignName()));
        view.put("smsTemplateCode", config == null ? "" : nvl(config.getSmsTemplateCode()));
        view.put("smsParamKey", config == null || !notBlank(config.getSmsParamKey()) ? "content" : config.getSmsParamKey());
        view.put("smsFallbackOnly", config == null || config.getSmsFallbackOnly() == null
                || config.getSmsFallbackOnly() == 1);
        view.put("testPhone", config == null ? "" : nvl(config.getTestPhone()));
        view.put("updatedAt", config == null ? null : config.getUpdatedAt());
        return view;
    }

    public Map<String, Object> save(Long orgId, Map<String, Object> body) {
        SysWechatMpConfig config = config(orgId);
        if (config == null) {
            config = new SysWechatMpConfig();
            config.setOrgId(orgId);
        }
        if (body.containsKey("appId")) config.setAppId(text(body.get("appId")));
        if (body.containsKey("appSecret")) {
            String secret = text(body.get("appSecret"));
            // 前端回传掩码时保持原密钥不变
            if (!secret.contains("****")) {
                config.setAppSecret(secret);
            }
        }
        if (body.containsKey("enabled")) {
            config.setEnabled(Boolean.TRUE.equals(body.get("enabled"))
                    || "1".equals(String.valueOf(body.get("enabled"))) ? 1 : 0);
        }
        if (body.containsKey("lessonTemplateId")) config.setLessonTemplateId(text(body.get("lessonTemplateId")));
        if (body.containsKey("feedbackTemplateId")) config.setFeedbackTemplateId(text(body.get("feedbackTemplateId")));
        if (body.containsKey("surveyTemplateId")) config.setSurveyTemplateId(text(body.get("surveyTemplateId")));
        if (body.containsKey("testOpenid")) config.setTestOpenid(text(body.get("testOpenid")));
        if (body.containsKey("mpType")) config.setMpType(text(body.get("mpType")));
        if (body.containsKey("kfFallback")) config.setKfFallback(asFlag(body.get("kfFallback")));
        if (body.containsKey("smsEnabled")) config.setSmsEnabled(asFlag(body.get("smsEnabled")));
        if (body.containsKey("smsProvider")) config.setSmsProvider(text(body.get("smsProvider")));
        if (body.containsKey("smsAccessKey")) config.setSmsAccessKey(text(body.get("smsAccessKey")));
        if (body.containsKey("smsAccessSecret")) {
            String secret = text(body.get("smsAccessSecret"));
            if (!secret.contains("****")) {
                config.setSmsAccessSecret(secret);
            }
        }
        if (body.containsKey("smsSignName")) config.setSmsSignName(text(body.get("smsSignName")));
        if (body.containsKey("smsTemplateCode")) config.setSmsTemplateCode(text(body.get("smsTemplateCode")));
        if (body.containsKey("smsParamKey")) config.setSmsParamKey(text(body.get("smsParamKey")));
        if (body.containsKey("smsFallbackOnly")) config.setSmsFallbackOnly(asFlag(body.get("smsFallbackOnly")));
        if (body.containsKey("testPhone")) config.setTestPhone(text(body.get("testPhone")));
        config.setUpdatedAt(LocalDateTime.now());
        if (config.getId() == null) {
            configMapper.insert(config);
        } else {
            configMapper.updateById(config);
        }
        tokenCache.remove(orgId);
        return view(orgId);
    }

    /**
     * 配置页测试：校验 appId/secret 能否换到 access_token，并向 testOpenid 发一条模板消息
     */
    public Map<String, Object> test(Long orgId) {
        SysWechatMpConfig config = requireUsable(orgId);
        String token = accessToken(config);
        String templateId = firstNotBlank(config.getLessonTemplateId(), config.getFeedbackTemplateId(),
                config.getSurveyTemplateId());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tokenOk", true);
        if (!notBlank(config.getTestOpenid())) {
            result.put("message", "access_token 获取成功；填写测试 openid 后可发送测试消息");
            result.put("sent", false);
            return result;
        }
        if (!notBlank(templateId)) {
            // 订阅号没有模板消息，测试时改用客服消息，验证 openid 与接口是否可用
            if (config.getKfFallback() != null && config.getKfFallback() == 1) {
                boolean sent = sendCustomText(config, null, config.getTestOpenid(),
                        "启明AI 测试消息", "客服消息通道可用，家长会收到这类文字通知");
                result.put("sent", sent);
                result.put("channel", "KEFU");
                result.put("message", sent ? "客服消息已发送，请让家长查看公众号会话"
                        : "客服消息发送失败，请查看发送日志（订阅号需家长 48 小时内互动过）");
                return result;
            }
            result.put("message", "access_token 获取成功；服务号请填写模板 ID，订阅号请打开「客服消息兜底」再测试");
            result.put("sent", false);
            return result;
        }
        sendTemplate(config, null, config.getTestOpenid(), templateId,
                "启明AI 测试消息", "配置正确，家长会收到这类服务通知", null, token);
        result.put("sent", true);
        result.put("channel", "TEMPLATE");
        result.put("message", "测试消息已发送，请让家长查看微信服务通知");
        return result;
    }

    public List<Map<String, Object>> logs(Long orgId, int limit) {
        int size = Math.max(1, Math.min(limit, 200));
        return logMapper.selectList(new LambdaQueryWrapper<SysWechatMpLog>()
                        .eq(SysWechatMpLog::getOrgId, orgId)
                        .orderByDesc(SysWechatMpLog::getId)
                        .last("limit " + size))
                .stream().map(item -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", item.getId());
                    row.put("studentId", item.getStudentId());
                    row.put("openid", item.getOpenid());
                    row.put("templateId", item.getTemplateId());
                    row.put("title", item.getTitle());
                    row.put("content", item.getContent());
                    row.put("status", item.getStatus());
                    row.put("error", item.getError());
                    row.put("createdAt", item.getCreatedAt());
                    return row;
                }).toList();
    }

    /**
     * 发送一条模板消息并落发送日志；失败抛异常由调用方决定是否继续
     */
    public void sendTemplate(SysWechatMpConfig config, Long studentId, String openid, String templateId,
                             String title, String content, String url, String cachedToken) {
        String token = cachedToken != null ? cachedToken : accessToken(config);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("first", value(title));
        data.put("keyword1", value(title));
        data.put("keyword2", value(content == null ? "" : content));
        data.put("remark", value("如有疑问请直接联系任课老师"));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("touser", openid);
        payload.put("template_id", templateId);
        if (url != null && !url.isBlank()) {
            payload.put("url", url);
        }
        payload.put("data", data);

        String error = null;
        try {
            String body = objectMapper.writeValueAsString(payload);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(SEND_URL + "?access_token=" + encode(token)))
                    .timeout(Duration.ofSeconds(12))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode node = objectMapper.readTree(response.body());
            int errcode = node.path("errcode").asInt(-1);
            if (errcode == 0) {
                writeLog(config.getOrgId(), studentId, openid, templateId, title, content, "SENT", null);
                return;
            }
            if (errcode == 40001 || errcode == 42001) {
                // access_token 过期或被刷新：清缓存后重试一次
                tokenCache.remove(config.getOrgId());
                sendTemplate(config, studentId, openid, templateId, title, content, url, null);
                return;
            }
            error = "微信返回 " + errcode + "：" + node.path("errmsg").asText("");
        } catch (Exception e) {
            error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        }
        writeLog(config.getOrgId(), studentId, openid, templateId, title, content, "FAILED", error);
        throw new BizException("微信模板消息发送失败：" + error);
    }

    /**
     * 站内消息同步推微信服务通知：未配置公众号 / 家长未绑定 openid 时静默跳过，不影响站内消息
     */
    /**
     * 家校消息微信触达：服务号优先模板消息，模板不可用或订阅号时走客服消息
     *
     * @return 是否通过微信通道送达
     */
    public boolean deliverToParent(Long orgId, Long studentId, String openid, String type,
                                   String title, String content) {
        if (orgId == null || !notBlank(openid)) {
            return false;
        }
        SysWechatMpConfig config = config(orgId);
        if (config == null || config.getEnabled() == null || config.getEnabled() != 1
                || !notBlank(config.getAppId()) || !notBlank(config.getAppSecret())) {
            return false;
        }
        String templateId = templateFor(config, type);
        if (notBlank(templateId)) {
            try {
                sendTemplate(config, studentId, openid, templateId, title, content,
                        templateLinkUrl(config.getOrgId(), studentId), null);
                return true;
            } catch (Exception e) {
                log.warn("wechat template failed student={}, type={}, reason={}", studentId, type, e.getMessage());
            }
        }
        if (config.getKfFallback() != null && config.getKfFallback() == 1) {
            return sendCustomText(config, studentId, openid, title, content);
        }
        return false;
    }

    /**
     * 公众号客服消息：订阅号没有模板消息时的主要通道，要求家长 48 小时内与公众号互动过
     */
    public boolean sendCustomText(SysWechatMpConfig config, Long studentId, String openid,
                                  String title, String content) {
        if (config == null || !notBlank(openid)) {
            return false;
        }
        String error = null;
        try {
            String token = accessToken(config);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("touser", openid);
            payload.put("msgtype", "text");
            payload.put("text", Map.of("content", clipText(
                    (nvl(title) + "\n" + nvl(content)).trim(), 500)));
            String body = objectMapper.writeValueAsString(payload);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(SEND_CUSTOM_URL + "?access_token=" + encode(token)))
                    .timeout(Duration.ofSeconds(12))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode node = objectMapper.readTree(response.body());
            int errcode = node.path("errcode").asInt(-1);
            if (errcode == 0) {
                writeLog(config.getOrgId(), studentId, openid, "KEFU", title, content, "SENT", null);
                return true;
            }
            error = "微信返回 " + errcode + "：" + node.path("errmsg").asText("");
        } catch (Exception e) {
            error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        }
        writeLog(config.getOrgId(), studentId, openid, "KEFU", title, content, "FAILED", error);
        log.warn("wechat kefu failed student={}, reason={}", studentId, error);
        return false;
    }

    private String templateFor(SysWechatMpConfig config, String type) {
        String normalized = type == null ? "" : type.toUpperCase();
        if (normalized.contains("SURVEY")) {
            return firstNotBlank(config.getSurveyTemplateId(), config.getFeedbackTemplateId(),
                    config.getLessonTemplateId());
        }
        if (normalized.contains("FEEDBACK") || normalized.contains("HOMEWORK")
                || normalized.contains("ALBUM") || normalized.contains("GROWTH")) {
            return firstNotBlank(config.getFeedbackTemplateId(), config.getLessonTemplateId(),
                    config.getSurveyTemplateId());
        }
        return firstNotBlank(config.getLessonTemplateId(), config.getFeedbackTemplateId(),
                config.getSurveyTemplateId());
    }

    /** 家长端链接统一带机构参数，登录页据此展示对应机构的登录方式与开关 */
    private String parentUrl(Long orgId) {
        String base = baseUrl();
        String url = base + "/m/child/notices";
        try {
            String code = orgCode(orgId);
            if (!code.isBlank()) {
                url += "?org=" + encode(code);
            }
        } catch (Exception ignored) {
            // 机构查询失败时保持原始链接
        }
        return url;
    }

    private String orgCode(Long orgId) {
        com.qiming.ai.entity.Org org = orgId == null ? null : orgMapper.selectById(orgId);
        if (org == null) {
            return "";
        }
        return org.getCode() == null || org.getCode().isBlank()
                ? String.valueOf(org.getId()) : org.getCode().trim();
    }

    /**
     * 模板消息 / 通知里的家长链接：带签名的绑定链接，点击后微信授权自动绑定并登录，
     * 登录成功后跳回家长消息中心；未配置签名或失败时退回普通家长端链接。
     */
    private String templateLinkUrl(Long orgId, Long studentId) {
        if (orgId != null && studentId != null) {
            try {
                String token = loginLinkSigner.signBindToken(orgId, studentId, 7L * 24 * 3600);
                String code = orgCode(orgId);
                StringBuilder sb = new StringBuilder(baseUrl()).append("/login?bind=").append(encode(token));
                if (!code.isBlank()) {
                    sb.append("&org=").append(encode(code));
                }
                sb.append("&redirect=").append(encode("/m/child/notices"));
                return sb.toString();
            } catch (Exception ignored) {
                // 签名失败时退回普通链接
            }
        }
        return parentUrl(orgId);
    }

    public String accessToken(SysWechatMpConfig config) {
        long now = System.currentTimeMillis();
        CachedToken cached = tokenCache.get(config.getOrgId());
        if (cached != null && cached.expireAt() > now) {
            return cached.token();
        }
        String url = TOKEN_URL + "?grant_type=client_credential&appid=" + encode(config.getAppId())
                + "&secret=" + encode(config.getAppSecret());
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url)).timeout(Duration.ofSeconds(10)).GET().build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode node = objectMapper.readTree(response.body());
            String token = node.path("access_token").asText("");
            if (token.isBlank()) {
                throw new BizException("获取微信 access_token 失败："
                        + node.path("errmsg").asText("请检查 appId 与 appSecret"));
            }
            long expiresIn = node.path("expires_in").asLong(7200);
            tokenCache.put(config.getOrgId(),
                    new CachedToken(token, now + Math.max(60, expiresIn - 300) * 1000));
            return token;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("连接微信服务器失败：" + e.getMessage());
        }
    }

    public SysWechatMpConfig requireUsable(Long orgId) {
        SysWechatMpConfig config = config(orgId);
        if (config == null || !notBlank(config.getAppId()) || !notBlank(config.getAppSecret())) {
            throw new BizException("还没有配置微信服务号，请先在「家校触达」里填写 appId 与 appSecret");
        }
        return config;
    }

    private void writeLog(Long orgId, Long studentId, String openid, String templateId,
                          String title, String content, String status, String error) {
        try {
            SysWechatMpLog record = new SysWechatMpLog();
            record.setOrgId(orgId);
            record.setStudentId(studentId);
            record.setOpenid(openid);
            record.setTemplateId(templateId);
            record.setTitle(title == null ? "" : title.length() > 150 ? title.substring(0, 150) : title);
            record.setContent(content == null ? "" : content.length() > 480 ? content.substring(0, 480) : content);
            record.setStatus(status);
            record.setError(error == null ? null : error.length() > 480 ? error.substring(0, 480) : error);
            record.setCreatedAt(LocalDateTime.now());
            logMapper.insert(record);
        } catch (Exception e) {
            log.warn("write wechat mp log failed: {}", e.getMessage());
        }
    }

    private Map<String, Object> value(String text) {
        Map<String, Object> node = new LinkedHashMap<>();
        String safe = text == null ? "" : text;
        node.put("value", safe.length() > 190 ? safe.substring(0, 190) : safe);
        return node;
    }

    private static String encode(String raw) {
        return URLEncoder.encode(raw == null ? "" : raw, StandardCharsets.UTF_8);
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static String nvl(String value) {
        return value == null ? "" : value;
    }

    private static String nvl(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static Integer asFlag(Object value) {
        return Boolean.TRUE.equals(value)
                || "1".equals(String.valueOf(value))
                || "true".equalsIgnoreCase(String.valueOf(value)) ? 1 : 0;
    }

    private static String clipText(String value, int max) {
        String safe = value == null ? "" : value;
        return safe.length() <= max ? safe : safe.substring(0, max);
    }

    private static String firstNotBlank(String... values) {
        for (String value : values) {
            if (notBlank(value)) {
                return value;
            }
        }
        return "";
    }

    @SuppressWarnings("unused")
    private static boolean same(Long a, Long b) {
        return Objects.equals(a, b);
    }
}
