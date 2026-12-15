package com.qiming.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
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
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 豆包（火山引擎）录音文件识别大模型。
 * 与 jh-ai 一致：X-Api-Key 放 API Key（开发 Key），X-Api-Resource-Id=volc.seedasr.auc，
 * 提交走 /api/v3/auc/bigmodel/submit（audio.url 公网地址），查询走 /query，请求体为空。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AsrService {

    private static final List<String> FORMATS = List.of("wav", "mp3", "ogg", "m4a", "aac", "amr", "raw");

    private final ObjectMapper objectMapper;

    @Value("${qiming.asr.enabled:true}")
    private boolean enabled;
    @Value("${qiming.asr.api-key:}")
    private String apiKey;
    @Value("${qiming.asr.resource-id:volc.seedasr.auc}")
    private String resourceId;
    @Value("${qiming.asr.endpoint:https://openspeech.bytedance.com}")
    private String endpoint;
    @Value("${qiming.public-base-url:http://127.0.0.1:8080}")
    private String publicBaseUrl;
    @Value("${qiming.jwt.secret:qiming}")
    private String signSecret;
    @Value("${qiming.upload-dir:./uploads}")
    private String uploadDir;

    public boolean available() {
        return enabled && apiKey != null && !apiKey.isBlank();
    }

    /**
     * 识别服务器上已上传的录音（/api/files 路径），读不到文件时返回 null
     */
    public String transcribeUpload(String audioKey) {
        if (audioKey == null || audioKey.isBlank()) {
            return null;
        }
        Path path = resolve(audioKey);
        if (path == null || !Files.exists(path)) {
            return null;
        }
        String format = formatOf(path.getFileName().toString());
        if (!FORMATS.contains(format)) {
            throw new BizException("录音格式不支持（" + format + "），请用新版页面重新录制");
        }
        try {
            long size = Files.size(path);
            if (size <= 1024 || size > 20L * 1024 * 1024) {
                throw new BizException(502, "录音文件大小异常，无法识别");
            }
            return transcribeUrl(signedUrl(audioKey), format);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("asr read upload failed: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 语音问答等即时上传：先落盘拿到公网地址，识别完删除临时文件
     */
    public String transcribe(byte[] audio, String format) {
        if (audio == null || audio.length < 512) {
            throw new BizException("录音太短，请重新录制");
        }
        String safeFormat = FORMATS.contains(format) ? format : "wav";
        Path target = null;
        try {
            Path dir = Paths.get(uploadDir, "asr-tmp", LocalDate.now().toString()).toAbsolutePath().normalize();
            Files.createDirectories(dir);
            target = dir.resolve(UUID.randomUUID().toString().replace("-", "") + "." + safeFormat);
            Files.write(target, audio);
            return transcribeUrl(signedUrl("/api/files/asr-tmp/" + LocalDate.now() + "/" + target.getFileName()), safeFormat);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(502, "语音识别失败：" + e.getMessage());
        } finally {
            if (target != null) {
                try {
                    Files.deleteIfExists(target);
                } catch (Exception ignore) {
                    // 临时文件清理失败不影响识别结果
                }
            }
        }
    }

    /**
     * 轻量连通性测试：用随机任务号查一次 query，不提交音频、不产生转写费用。
     * 45000092（任务不存在）说明 Key 与资源可用。
     */
    public Map<String, Object> probe() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("endpoint", endpoint);
        result.put("resourceId", resourceId);
        result.put("configured", available());
        if (!available()) {
            result.put("ok", false);
            result.put("message", "还没有配置豆包语音识别的 API Key");
            return result;
        }
        try {
            HttpResponse<String> response = call("/api/v3/auc/bigmodel/query",
                    UUID.randomUUID().toString(), Map.of(), false);
            String code = response.headers().firstValue("X-Api-Status-Code").orElse("");
            String message = response.headers().firstValue("X-Api-Message").orElse("");
            boolean ok = "45000092".equals(code) || "20000000".equals(code) || "20000001".equals(code);
            result.put("ok", ok);
            result.put("code", code);
            result.put("message", ok
                    ? "Key 可用，录音识别资源已授权（本次只查随机任务，未产生转写费用）"
                    : "豆包语音拒绝：[" + code + "] " + (message.isBlank() ? truncate(response.body(), 120) : message));
        } catch (BizException e) {
            result.put("ok", false);
            result.put("message", e.getMessage());
        } catch (Exception e) {
            result.put("ok", false);
            result.put("message", "连通失败：" + e.getMessage());
        }
        return result;
    }

    /**
     * 公网可访问的临时地址：豆包需要自己拉取音频，签名 10 分钟有效
     */
    public String signedUrl(String audioKey) {
        long exp = System.currentTimeMillis() / 1000 + 600;
        String sig = sign(audioKey, exp);
        String base = publicBaseUrl.endsWith("/") ? publicBaseUrl.substring(0, publicBaseUrl.length() - 1) : publicBaseUrl;
        return base + "/api/public/asr-audio?key=" + URLEncoder.encode(audioKey, StandardCharsets.UTF_8)
                + "&exp=" + exp + "&sig=" + sig;
    }

    public boolean verify(String audioKey, long exp, String sig) {
        if (audioKey == null || sig == null || exp < System.currentTimeMillis() / 1000) {
            return false;
        }
        return sign(audioKey, exp).equalsIgnoreCase(sig);
    }

    public Path resolve(String audioKey) {
        try {
            String relative = audioKey.startsWith("/api/files/") ? audioKey.substring("/api/files/".length())
                    : audioKey.startsWith("/") ? audioKey.substring(1) : audioKey;
            Path base = Paths.get(uploadDir).toAbsolutePath().normalize();
            Path path = base.resolve(relative).normalize();
            return path.startsWith(base) ? path : null;
        } catch (Exception e) {
            return null;
        }
    }

    private String transcribeUrl(String audioUrl, String format) {
        if (!available()) {
            throw new BizException(502, "语音识别未配置，请在系统设置里填写豆包语音识别的 API Key");
        }
        String reqId = UUID.randomUUID().toString();
        try {
            Map<String, Object> audioBody = new LinkedHashMap<>();
            audioBody.put("url", audioUrl);
            audioBody.put("format", format);

            Map<String, Object> requestBody = new LinkedHashMap<>();
            requestBody.put("model_name", "bigmodel");
            requestBody.put("enable_itn", true);
            requestBody.put("enable_punc", true);
            requestBody.put("show_utterances", true);

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("user", Map.of("uid", "qiming"));
            body.put("audio", audioBody);
            body.put("request", requestBody);

            HttpResponse<String> submit = call("/api/v3/auc/bigmodel/submit", reqId, body, true);
            String submitCode = submit.headers().firstValue("X-Api-Status-Code").orElse("");
            if (!"20000000".equals(submitCode)) {
                throw asrError(submit);
            }
            for (int attempt = 0; attempt < 30; attempt++) {
                Thread.sleep(attempt == 0 ? 800 : 1200);
                HttpResponse<String> response = call("/api/v3/auc/bigmodel/query", reqId, Map.of(), false);
                String code = response.headers().firstValue("X-Api-Status-Code").orElse("");
                if ("20000001".equals(code) || "20000002".equals(code)) {
                    continue;
                }
                if ("20000003".equals(code)) {
                    return "";
                }
                if (!"20000000".equals(code)) {
                    throw asrError(response);
                }
                String text = extractText(response.body());
                if (text != null && !text.isBlank()) {
                    return text.trim();
                }
            }
            throw new BizException(502, "语音识别超时，请重试");
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("asr request failed: {}", e.getMessage());
            throw new BizException(502, "语音识别失败：" + e.getMessage());
        }
    }

    private HttpResponse<String> call(String path, String reqId, Map<String, Object> body, boolean submit) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(endpoint + path))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json")
                .header("X-Api-Key", apiKey)
                .header("X-Api-Resource-Id", resourceId)
                .header("X-Api-Request-Id", reqId)
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)));
        if (submit) {
            builder.header("X-Api-Sequence", "-1");
        }
        HttpResponse<String> response = client().send(builder.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() >= 400) {
            throw asrError(response);
        }
        return response;
    }

    private HttpClient client() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    private BizException asrError(HttpResponse<String> response) {
        String message = response.headers().firstValue("X-Api-Message").orElse("");
        String code = response.headers().firstValue("X-Api-Status-Code").orElse("");
        if ("45000010".equals(code)) {
            return new BizException(502, "豆包语音识别未授权（45000010），请检查 API Key 与录音识别资源是否开通");
        }
        if (response.statusCode() == 401 || response.statusCode() == 403) {
            return new BizException(502, "豆包语音识别鉴权失败：" + truncate(message, 80));
        }
        return new BizException(502, "豆包语音识别失败（" + code + "）：" + truncate(message, 100));
    }

    private String extractText(String payload) {
        try {
            JsonNode root = objectMapper.readTree(payload);
            JsonNode result = root.path("result");
            String text = result.path("text").asText("");
            if (!text.isBlank()) {
                return text;
            }
            StringBuilder builder = new StringBuilder();
            for (JsonNode utterance : result.path("utterances")) {
                String line = utterance.path("text").asText("");
                if (!line.isBlank()) {
                    builder.append(line);
                }
            }
            return builder.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private String formatOf(String name) {
        int index = name.lastIndexOf('.');
        return index >= 0 ? name.substring(index + 1).toLowerCase() : "";
    }

    private String sign(String audioKey, long exp) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(signSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal((audioKey + "\n" + exp).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            return "";
        }
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        String text = value.replaceAll("\\s+", " ").trim();
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }
}
