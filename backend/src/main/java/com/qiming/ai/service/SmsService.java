package com.qiming.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.entity.SysSmsLog;
import com.qiming.ai.entity.SysWechatMpConfig;
import com.qiming.ai.mapper.SysSmsLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 短信触达：目前对接阿里云短信（SendSms），未配置或发送失败都不影响站内消息
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SmsService {

    private static final String ENDPOINT = "https://dysmsapi.aliyuncs.com/";
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter
            .ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);

    private final SysSmsLogMapper smsLogMapper;
    private final WechatMpService wechatMpService;
    private final ObjectMapper objectMapper;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .build();

    /**
     * 家校消息的短信兜底：微信已送达且配置为「仅失败时发送」就直接跳过
     */
    public boolean notifyParent(Long orgId, Long studentId, String phone, String title, String content,
                                boolean wechatDelivered) {
        SysWechatMpConfig config = wechatMpService.config(orgId);
        if (config == null || config.getSmsEnabled() == null || config.getSmsEnabled() != 1) {
            return false;
        }
        if (config.getSmsFallbackOnly() != null && config.getSmsFallbackOnly() == 1 && wechatDelivered) {
            return false;
        }
        if (!validPhone(phone)) {
            return false;
        }
        if (!ready(config)) {
            return false;
        }
        return sendAliyun(config, studentId, phone, title, buildText(title, content));
    }

    /** 当前机构短信通道是否已配置可用（不检查业务开关） */
    public boolean ready(Long orgId) {
        SysWechatMpConfig config = wechatMpService.config(orgId);
        return config != null && ready(config);
    }

    /**
     * 通用短信发送：沉睡客户唤醒等业务动作直接调用，是否开启由业务开关控制
     */
    public boolean sendText(Long orgId, Long studentId, String phone, String title, String content) {
        SysWechatMpConfig config = wechatMpService.config(orgId);
        if (config == null || !ready(config) || !validPhone(phone)) {
            return false;
        }
        return sendAliyun(config, studentId, phone, title, buildText(title, content));
    }

    /**
     * 配置页测试短信：直接返回结果给前端提示
     */
    public Map<String, Object> test(Long orgId, String phone) {
        Map<String, Object> result = new LinkedHashMap<>();
        SysWechatMpConfig config = wechatMpService.config(orgId);
        if (config == null || config.getSmsEnabled() == null || config.getSmsEnabled() != 1) {
            result.put("sent", false);
            result.put("message", "短信触达未启用，请先打开启用开关并保存");
            return result;
        }
        if (!validPhone(phone)) {
            result.put("sent", false);
            result.put("message", "请填写正确的 11 位手机号");
            return result;
        }
        if (!ready(config)) {
            result.put("sent", false);
            result.put("message", "请先补齐短信 AccessKey、签名和模板 CODE");
            return result;
        }
        String text = buildText("启明AI 测试短信", "收到这条短信说明短信触达配置正确");
        boolean sent = sendAliyun(config, null, phone, "启明AI 测试短信", text);
        result.put("sent", sent);
        result.put("message", sent ? "测试短信已提交，请查看手机" : "发送失败，请查看短信日志里的失败原因");
        return result;
    }

    private boolean ready(SysWechatMpConfig config) {
        if (!"ALIYUN".equalsIgnoreCase(nvl(config.getSmsProvider(), "ALIYUN"))) {
            return false;
        }
        return notBlank(config.getSmsAccessKey()) && notBlank(config.getSmsAccessSecret())
                && notBlank(config.getSmsSignName()) && notBlank(config.getSmsTemplateCode());
    }

    private boolean sendAliyun(SysWechatMpConfig config, Long studentId, String phone,
                               String title, String content) {
        String error = null;
        try {
            TreeMap<String, String> params = new TreeMap<>();
            params.put("AccessKeyId", config.getSmsAccessKey());
            params.put("Action", "SendSms");
            params.put("Format", "JSON");
            params.put("PhoneNumbers", phone);
            params.put("RegionId", "cn-hangzhou");
            params.put("SignName", config.getSmsSignName());
            params.put("SignatureMethod", "HMAC-SHA1");
            params.put("SignatureNonce", UUID.randomUUID().toString());
            params.put("SignatureVersion", "1.0");
            params.put("TemplateCode", config.getSmsTemplateCode());
            String paramKey = notBlank(config.getSmsParamKey()) ? config.getSmsParamKey().trim() : "content";
            params.put("TemplateParam", objectMapper.writeValueAsString(Map.of(paramKey, content)));
            params.put("Timestamp", TIMESTAMP.format(java.time.Instant.now()));
            params.put("Version", "2017-05-25");

            String canonical = params.entrySet().stream()
                    .map(e -> percent(e.getKey()) + "=" + percent(e.getValue()))
                    .collect(Collectors.joining("&"));
            String stringToSign = "GET&" + percent("/") + "&" + percent(canonical);
            String signature = hmacSha1(config.getSmsAccessSecret() + "&", stringToSign);
            String url = ENDPOINT + "?Signature=" + percent(signature) + "&" + canonical;

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(12))
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode node = objectMapper.readTree(response.body());
            String code = node.path("Code").asText("");
            if ("OK".equalsIgnoreCase(code)) {
                writeLog(config.getOrgId(), studentId, phone, title, content, "SENT", null);
                return true;
            }
            error = code + "：" + node.path("Message").asText("");
        } catch (Exception e) {
            error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        }
        writeLog(config.getOrgId(), studentId, phone, title, content, "FAILED", error);
        log.warn("sms send failed phone={}, reason={}", maskPhone(phone), error);
        return false;
    }

    private void writeLog(Long orgId, Long studentId, String phone, String title, String content,
                          String status, String error) {
        try {
            SysSmsLog record = new SysSmsLog();
            record.setOrgId(orgId);
            record.setStudentId(studentId);
            record.setPhone(maskPhone(phone));
            record.setTitle(title == null ? "" : clip(title, 150));
            record.setContent(clip(content, 480));
            record.setProvider("ALIYUN");
            record.setStatus(status);
            record.setError(error == null ? null : clip(error, 480));
            record.setCreatedAt(LocalDateTime.now());
            smsLogMapper.insert(record);
        } catch (Exception e) {
            log.warn("write sms log failed: {}", e.getMessage());
        }
    }

    private String buildText(String title, String content) {
        String text = (nvl(title, "") + " " + nvl(content, "")).replaceAll("\\s+", " ").trim();
        return clip(text, 180);
    }

    private static String hmacSha1(String secret, String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
        return Base64.getEncoder().encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
    }

    private static String percent(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8)
                .replace("+", "%20")
                .replace("*", "%2A")
                .replace("%7E", "~");
    }

    private static boolean validPhone(String phone) {
        return phone != null && phone.matches("^1\\d{10}$");
    }

    private static String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    private static String clip(String value, int max) {
        String text = value == null ? "" : value;
        return text.length() <= max ? text : text.substring(0, max);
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
}
