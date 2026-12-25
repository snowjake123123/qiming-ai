package com.qiming.ai.service;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 企微 Bot Secret 的 AES-256-GCM 加解密：密钥来自环境变量 QIMING_BOT_SECRET_KEY，
 * 未配置时使用本地兜底密钥（仅便于开发联调），密文格式 base64(iv + ciphertext + tag)。
 */
@Slf4j
@Component
public class WecomAiBotCrypto {

    private static final String FALLBACK_KEY = "qiming-ai-wecom-bot-local-dev-key-2026";
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    @Value("${qiming.bot.secret-key:}")
    private String configuredKey;

    private SecretKeySpec keySpec;
    private final SecureRandom random = new SecureRandom();

    @PostConstruct
    public void init() {
        String raw = configuredKey == null ? "" : configuredKey.trim();
        byte[] keyBytes;
        if (raw.isEmpty()) {
            keyBytes = sha256(FALLBACK_KEY);
            log.warn("QIMING_BOT_SECRET_KEY 未配置，企微 AI 助理 Secret 使用本地兜底密钥加密；生产环境请配置 32 字节 Base64 密钥");
        } else {
            byte[] decoded = null;
            try {
                decoded = Base64.getDecoder().decode(raw);
            } catch (Exception ignored) {
                // 非 Base64 按普通字符串派生
            }
            keyBytes = decoded != null && decoded.length == 32 ? decoded : sha256(raw);
        }
        this.keySpec = new SecretKeySpec(keyBytes, "AES");
    }

    public String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) {
            return null;
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
            return Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("Bot Secret 加密失败", e);
        }
    }

    public String decrypt(String encrypted) {
        if (encrypted == null || encrypted.isEmpty()) {
            return null;
        }
        try {
            byte[] combined = Base64.getDecoder().decode(encrypted);
            if (combined.length <= IV_LENGTH) {
                return null;
            }
            byte[] iv = new byte[IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, IV_LENGTH);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
            byte[] plain = cipher.doFinal(combined, IV_LENGTH, combined.length - IV_LENGTH);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("bot secret decrypt failed: {}", e.getMessage());
            return null;
        }
    }

    public static String maskId(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String text = value.trim();
        if (text.length() <= 8) {
            return text.substring(0, Math.min(3, text.length())) + "****";
        }
        return text.substring(0, 4) + "****" + text.substring(text.length() - 4);
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
