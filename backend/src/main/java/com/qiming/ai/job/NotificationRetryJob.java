package com.qiming.ai.job;

import com.qiming.ai.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 家长触达失败重试：微信/短信临时不可用时，每 30 分钟补发一次，最多 3 次
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationRetryJob {

    private final NotificationService notificationService;

    @Scheduled(cron = "0 */30 * * * ?")
    public void run() {
        try {
            int delivered = notificationService.retryFailed(100);
            if (delivered > 0) {
                log.info("notification retry delivered count={}", delivered);
            }
        } catch (Exception e) {
            log.warn("notification retry job failed: {}", e.getMessage());
        }
    }
}
