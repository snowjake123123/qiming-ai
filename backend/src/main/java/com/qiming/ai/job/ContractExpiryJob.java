package com.qiming.ai.job;

import com.qiming.ai.service.ContractService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 待签署合同过期扫描：PENDING_SIGN 超过 expireAt 自动置 EXPIRED，作废 / 重签不受影响。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ContractExpiryJob {

    private final ContractService contractService;

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        run();
    }

    @Scheduled(cron = "0 10 2 * * ?")
    public void scheduled() {
        run();
    }

    public void run() {
        try {
            int expired = contractService.expireOverdue();
            if (expired > 0) {
                log.info("contracts expired: {}", expired);
            }
        } catch (Exception e) {
            log.warn("contract expiry scan failed: {}", e.getMessage());
        }
    }
}
