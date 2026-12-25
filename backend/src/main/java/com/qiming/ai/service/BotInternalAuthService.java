package com.qiming.ai.service;

import com.qiming.ai.common.BizException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 网关 ↔ 后端内部接口鉴权：HMAC-SHA256(timestamp + "\n" + nonce + "\n" + rawBody) + 60 秒时间窗 + nonce 防重放
 */
@Slf4j
@Service
public class BotInternalAuthService {

    private static final long MAX_SKEW_MS = 60_000L;
    private static final long NONCE_TTL_MS = 300_000L;

    @Value("${qiming.bot.internal-secret:qiming-bot-internal-secret-2026}")
    private String internalSecret;

    private final Map<String, Long> nonces = new ConcurrentHashMap<>();

    public void verify(String timestamp, String nonce, String signature, String rawBody) {
        if (isBlank(timestamp) || isBlank(nonce) || isBlank(signature)) {
            throw new BizException(401, "缺少内部接口签名");
        }
        long ts;
        try {
            ts = Long.parseLong(timestamp.trim());
        } catch (NumberFormatException e) {
            throw new BizException(401, "签名时间戳格式错误");
        }
        long now = System.currentTimeMillis();
        if (Math.abs(now - ts) > MAX_SKEW_MS) {
            throw new BizException(401, "签名时间戳已过期");
        }
        String expected = sign(timestamp.trim(), nonce.trim(), rawBody == null ? "" : rawBody);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                signature.trim().toLowerCase().getBytes(StandardCharsets.UTF_8))) {
            throw new BizException(401, "内部接口签名校验失败");
        }
        nonces.entrySet().removeIf(e -> now - e.getValue() > NONCE_TTL_MS);
        if (nonces.putIfAbsent(nonce.trim(), now) != null) {
            throw new BizException(401, "重复的请求 nonce");
        }
    }

    public String sign(String timestamp, String nonce, String rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(internalSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal((timestamp + "\n" + nonce + "\n" + (rawBody == null ? "" : rawBody))
                    .getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("HMAC 签名失败", e);
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
