package com.qiming.ai.auth;

import com.qiming.ai.common.BizException;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 登录与 OAuth 接口的轻量频率限制：按 IP + 动作固定窗口计数，超限返回 429。
 * 单机内存实现，满足当前部署形态；后续多实例可替换为 Redis。
 */
@Service
public class LoginRateLimitService {

    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    private static final class Window {
        private long start;
        private int count;
    }

    public void check(String action, String ip, int limit, int windowSeconds) {
        String key = action + "|" + (ip == null ? "" : ip.trim());
        long now = System.currentTimeMillis();
        Window window = windows.computeIfAbsent(key, k -> new Window());
        synchronized (window) {
            if (window.start == 0 || now - window.start >= windowSeconds * 1000L) {
                window.start = now;
                window.count = 0;
            }
            window.count++;
            if (window.count > limit) {
                throw new BizException(429, "操作过于频繁，请稍后再试");
            }
        }
        if (windows.size() > 5000) {
            windows.entrySet().removeIf(entry -> now - entry.getValue().start > 3600_000L);
        }
    }
}
