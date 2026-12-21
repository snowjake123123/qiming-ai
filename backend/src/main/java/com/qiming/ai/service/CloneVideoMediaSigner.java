package com.qiming.ai.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;

/**
 * 克隆人视频临时公网素材地址签名：
 * OmniHuman 等外部服务拉取音频/图片时需要公网可访问的地址，这里生成带有效期、绑定企业与文件路径的短期链接，
 * 避免把登录 token 直接暴露给第三方，也避免素材被长期公开访问。
 */
@Component
public class CloneVideoMediaSigner {

    private static final long DEFAULT_TTL_SECONDS = 6 * 3600L;

    @Value("${qiming.jwt.secret:qiming-ai-education-2026-secret-key-please-change-in-production}")
    private String secret;
    @Value("${qiming.upload-dir:./uploads}")
    private String uploadDir;

    public String sign(Long orgId, String relativePath) {
        return sign(orgId, relativePath, Instant.now().getEpochSecond() + DEFAULT_TTL_SECONDS);
    }

    public String sign(Long orgId, String relativePath, long expiresAt) {
        String payload = orgId + "|" + relativePath + "|" + expiresAt;
        try {
            String encoded = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
            String signature = Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(encoded));
            return encoded + "." + signature;
        } catch (Exception e) {
            throw new IllegalStateException("clone media sign failed", e);
        }
    }

    /**
     * 校验并解析为服务器本地上传文件；签名错误、过期、越权路径统一返回 null
     */
    public Path resolve(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        int dot = token.lastIndexOf('.');
        if (dot <= 0 || dot == token.length() - 1) {
            return null;
        }
        String encoded = token.substring(0, dot);
        String signature = token.substring(dot + 1);
        try {
            String expected = Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(encoded));
            if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                    signature.getBytes(StandardCharsets.UTF_8))) {
                return null;
            }
            String payload = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
            String[] parts = payload.split("\\|", 3);
            if (parts.length != 3) {
                return null;
            }
            Long orgId = Long.valueOf(parts[0]);
            String relative = parts[1];
            long expiresAt = Long.parseLong(parts[2]);
            if (Instant.now().getEpochSecond() > expiresAt) {
                return null;
            }
            if (!relative.startsWith(orgId + "/") || relative.contains("..") || relative.startsWith("/")) {
                return null;
            }
            Path base = Paths.get(uploadDir).toAbsolutePath().normalize();
            Path orgBase = base.resolve(String.valueOf(orgId)).normalize();
            Path path = base.resolve(relative).normalize();
            if (!path.startsWith(orgBase) || !Files.isRegularFile(path)) {
                return null;
            }
            return path;
        } catch (Exception e) {
            return null;
        }
    }

    private byte[] hmac(String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
    }
}
