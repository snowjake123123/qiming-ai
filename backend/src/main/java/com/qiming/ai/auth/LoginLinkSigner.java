package com.qiming.ai.auth;

import com.qiming.ai.common.BizException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;

/**
 * 模板消息 / 通知里的家长绑定链接签名：无状态 HMAC 校验，链接带有效期，防伪造与篡改。
 */
@Component
public class LoginLinkSigner {

    private static final String PREFIX = "bind";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final byte[] key;

    public LoginLinkSigner(@Value("${qiming.jwt.secret}") String secret) {
        this.key = secret.getBytes(StandardCharsets.UTF_8);
    }

    public record BindPayload(Long orgId, Long studentId, long expiresAt, String nonce) {
    }

    /** 生成签名绑定 token：默认 7 天有效 */
    public String signBindToken(Long orgId, Long studentId, long ttlSeconds) {
        long exp = Instant.now().getEpochSecond() + Math.max(60, ttlSeconds);
        byte[] nonceBytes = new byte[6];
        RANDOM.nextBytes(nonceBytes);
        String nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(nonceBytes);
        String payload = PREFIX + ":" + orgId + ":" + studentId + ":" + exp + ":" + nonce;
        return encode(payload.getBytes(StandardCharsets.UTF_8)) + "." + encode(hmac(payload));
    }

    public BindPayload verifyBindToken(String token) {
        String text = token == null ? "" : token.trim();
        String[] parts = text.split("\\.");
        if (parts.length != 2) {
            throw new BizException("绑定链接无效，请联系老师重新获取");
        }
        String payload;
        byte[] signature;
        try {
            payload = new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8);
            signature = Base64.getUrlDecoder().decode(parts[1]);
        } catch (Exception e) {
            throw new BizException("绑定链接无效，请联系老师重新获取");
        }
        byte[] expected = hmac(payload);
        if (!MessageDigest.isEqual(expected, signature)) {
            throw new BizException("绑定链接校验失败，请联系老师重新获取");
        }
        String[] fields = payload.split(":");
        if (fields.length != 5 || !PREFIX.equals(fields[0])) {
            throw new BizException("绑定链接格式不正确，请联系老师重新获取");
        }
        Long orgId;
        Long studentId;
        long expiresAt;
        try {
            orgId = Long.valueOf(fields[1]);
            studentId = Long.valueOf(fields[2]);
            expiresAt = Long.parseLong(fields[3]);
        } catch (NumberFormatException e) {
            throw new BizException("绑定链接格式不正确，请联系老师重新获取");
        }
        if (expiresAt <= Instant.now().getEpochSecond()) {
            throw new BizException("绑定链接已过期，请联系老师重新获取");
        }
        return new BindPayload(orgId, studentId, expiresAt, fields[4]);
    }

    private byte[] hmac(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("签名失败", e);
        }
    }

    private String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
