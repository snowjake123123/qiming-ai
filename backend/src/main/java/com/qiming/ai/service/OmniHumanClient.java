package com.qiming.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.qiming.ai.common.BizException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;

/**
 * 火山引擎 OmniHuman 2.0 数字人口型同步客户端：
 * 单张人物照片 + 音频 → 口型、表情与头部动作随音频同步的数字人视频。
 * 接口：visual.volcengineapi.com（Action=CVSync2AsyncSubmitTask / CVSync2AsyncGetResult），
 * 使用火山引擎 AccessKey / SecretAccessKey 做 HMAC-SHA256 签名，密钥只从环境变量读取。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OmniHumanClient {

    private static final String SUBMIT_ACTION = "CVSync2AsyncSubmitTask";
    private static final String QUERY_ACTION = "CVSync2AsyncGetResult";
    private static final String VERSION = "2022-08-31";
    private static final DateTimeFormatter X_DATE = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
            .withZone(ZoneOffset.UTC);
    private static final HexFormat HEX = HexFormat.of();

    private final ObjectMapper objectMapper;

    @Value("${qiming.clone-video.omni.access-key:}")
    private String accessKey;
    @Value("${qiming.clone-video.omni.secret-key:}")
    private String secretKey;
    @Value("${qiming.clone-video.omni.host:https://visual.volcengineapi.com}")
    private String host;
    @Value("${qiming.clone-video.omni.region:cn-north-1}")
    private String region;
    @Value("${qiming.clone-video.omni.service:cv}")
    private String service;
    @Value("${qiming.clone-video.omni.req-key:realman_avatar_picture_omni20_cvtob}")
    private String reqKey;
    @Value("${qiming.clone-video.omni.poll-seconds:10}")
    private int pollSeconds;
    @Value("${qiming.clone-video.omni.timeout-minutes:30}")
    private int timeoutMinutes;

    public boolean available() {
        return accessKey != null && !accessKey.isBlank()
                && secretKey != null && !secretKey.isBlank();
    }

    public int pollSeconds() {
        return Math.max(3, pollSeconds);
    }

    public int timeoutMinutes() {
        return Math.max(5, timeoutMinutes);
    }

    /**
     * 提交口型同步任务，返回火山任务编号
     */
    public String submit(String imageBase64, String audioUrl) {
        if (!available()) {
            throw new BizException("口型同步服务未配置，请改用极速模板生成");
        }
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("req_key", reqKey);
            ArrayNode images = body.putArray("binary_data_base64");
            images.add(imageBase64);
            body.put("audio_url", audioUrl);
            body.put("enable_watermark", false);
            String json = objectMapper.writeValueAsString(body);
            JsonNode root = objectMapper.readTree(postSigned(SUBMIT_ACTION, json));
            int code = root.path("code").asInt(-1);
            if (code != 10000) {
                String message = root.path("message").asText("");
                log.warn("omni human submit rejected code={} message={}", code, message);
                throw new BizException(502, friendlyError(code, message));
            }
            String taskId = root.path("data").path("task_id").asText("");
            if (taskId.isBlank()) {
                throw new BizException(502, "口型同步服务未返回任务编号，请稍后重试");
            }
            return taskId;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("omni human submit failed: {}", e.getMessage());
            throw new BizException(502, "口型同步服务调用失败，请稍后重试");
        }
    }

    /**
     * 查询任务进度：GENERATING 继续轮询，DONE 返回视频地址；图片/文案审核等失败直接抛业务异常
     */
    public OmniResult query(String providerTaskId) {
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("req_key", reqKey);
            body.put("task_id", providerTaskId);
            String json = objectMapper.writeValueAsString(body);
            JsonNode root = objectMapper.readTree(postSigned(QUERY_ACTION, json));
            int code = root.path("code").asInt(-1);
            if (code != 10000) {
                String message = root.path("message").asText("");
                if (code == 50429 || code == 50430 || code == 50500 || code == 50501) {
                    // 限流/服务抖动属于可重试状态，交给轮询继续等待
                    log.warn("omni human query transient code={} message={}", code, message);
                    return new OmniResult("GENERATING", "");
                }
                log.warn("omni human query rejected code={} message={}", code, message);
                throw new BizException(502, friendlyError(code, message));
            }
            JsonNode data = root.path("data");
            String status = data.path("status").asText("");
            if ("done".equalsIgnoreCase(status)) {
                String videoUrl = data.path("video_url").asText("");
                if (videoUrl.isBlank()) {
                    throw new BizException(502, "口型同步生成失败，请更换照片或文案后重试");
                }
                return new OmniResult("DONE", videoUrl);
            }
            if ("not_found".equalsIgnoreCase(status)) {
                throw new BizException(502, "口型同步任务不存在或已过期，请重新生成");
            }
            if ("expired".equalsIgnoreCase(status)) {
                throw new BizException(502, "口型同步任务已过期，请重新生成");
            }
            // processing / in_queue / generating 等中间态
            return new OmniResult("GENERATING", "");
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            // 查询过程中的网络抖动不直接判失败，让轮询重试；超时由外层兜底
            log.warn("omni human query failed, retry later: {}", e.getMessage());
            return new OmniResult("GENERATING", "");
        }
    }

    /**
     * 下载生成的口型视频（火山返回的 video_url 只有 1 小时有效期，完成后立即落盘）
     */
    public void download(String videoUrl, Path target) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(videoUrl))
                    .timeout(Duration.ofSeconds(180))
                    .GET()
                    .build();
            HttpResponse<Path> response = client().send(request, HttpResponse.BodyHandlers.ofFile(target,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING));
            if (response.statusCode() != 200 || !Files.isRegularFile(target) || Files.size(target) < 10_000) {
                log.warn("omni human download failed status={} size={}", response.statusCode(),
                        Files.exists(target) ? Files.size(target) : 0);
                throw new BizException(502, "下载口型同步成片失败，请稍后重试");
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("omni human download error: {}", e.getMessage());
            throw new BizException(502, "下载口型同步成片失败，请稍后重试");
        }
    }

    private String postSigned(String action, String bodyJson) throws Exception {
        byte[] bodyBytes = bodyJson.getBytes(StandardCharsets.UTF_8);
        String xContentSha256 = sha256Hex(bodyBytes);
        String xDate = X_DATE.format(Instant.now());
        String shortDate = xDate.substring(0, 8);
        String contentType = "application/json";
        String signedHeaders = "host;x-date;x-content-sha256;content-type";
        String hostName = URI.create(host).getHost();
        String query = "Action=" + urlEncode(action) + "&Version=" + urlEncode(VERSION);
        String canonical = "POST\n/\n" + query + "\n"
                + "host:" + hostName + "\n"
                + "x-date:" + xDate + "\n"
                + "x-content-sha256:" + xContentSha256 + "\n"
                + "content-type:" + contentType + "\n\n"
                + signedHeaders + "\n"
                + xContentSha256;
        String hashCanonical = sha256Hex(canonical.getBytes(StandardCharsets.UTF_8));
        String scope = shortDate + "/" + region + "/" + service + "/request";
        String stringToSign = "HMAC-SHA256\n" + xDate + "\n" + scope + "\n" + hashCanonical;
        byte[] kDate = hmac(secretKey.getBytes(StandardCharsets.UTF_8), shortDate);
        byte[] kRegion = hmac(kDate, region);
        byte[] kService = hmac(kRegion, service);
        byte[] kSigning = hmac(kService, "request");
        String signature = HEX.formatHex(hmac(kSigning, stringToSign));
        String authorization = "HMAC-SHA256 Credential=" + accessKey + "/" + scope
                + ", SignedHeaders=" + signedHeaders + ", Signature=" + signature;

        HttpRequest request = HttpRequest.newBuilder(URI.create(trimSlash(host) + "/?" + query))
                .timeout(Duration.ofSeconds(90))
                .header("X-Date", xDate)
                .header("X-Content-Sha256", xContentSha256)
                .header("Content-Type", contentType)
                .header("Authorization", authorization)
                .POST(HttpRequest.BodyPublishers.ofByteArray(bodyBytes))
                .build();
        HttpResponse<String> response = client().send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() >= 500) {
            throw new IllegalStateException("omni human http " + response.statusCode());
        }
        return response.body();
    }

    private String friendlyError(int code, String message) {
        return switch (code) {
            case 50411 -> "照片未通过人像安全审核，请换一张清晰正脸照片后重试";
            case 50412, 50413 -> "口播文案未通过内容审核，请调整文案后重试";
            case 50511 -> "生成的视频未通过安全审核，请更换照片或文案后重试";
            case 50429 -> "口型同步请求过于频繁，请稍后重试";
            case 50430 -> "口型同步服务当前繁忙，请稍后重试";
            case 50500, 50501 -> "口型同步服务暂时繁忙，请稍后重试";
            default -> message != null && !message.isBlank()
                    ? "口型同步生成失败：" + message
                    : "口型同步生成失败（错误码 " + code + "），请稍后重试";
        };
    }

    private HttpClient client() {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        return HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static byte[] hmac(byte[] key, String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 按火山引擎签名规范做 RFC3986 百分号编码
     */
    private static String urlEncode(String source) {
        StringBuilder buf = new StringBuilder(source.length());
        for (byte raw : source.getBytes(StandardCharsets.UTF_8)) {
            int b = raw & 255;
            if ((b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z') || (b >= '0' && b <= '9')
                    || b == '-' || b == '_' || b == '.' || b == '~') {
                buf.append((char) b);
            } else if (b == ' ') {
                buf.append("%20");
            } else {
                buf.append('%');
                buf.append(Character.toUpperCase(Character.forDigit((b >> 4) & 15, 16)));
                buf.append(Character.toUpperCase(Character.forDigit(b & 15, 16)));
            }
        }
        return buf.toString();
    }

    private static String trimSlash(String value) {
        if (value == null) {
            return "";
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    public record OmniResult(String status, String videoUrl) {
    }
}
