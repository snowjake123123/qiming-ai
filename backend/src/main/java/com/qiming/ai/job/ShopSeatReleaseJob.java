package com.qiming.ai.job;

import com.qiming.ai.service.ShopSeatService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 锁座超时释放（规格 4.3）：每分钟扫一次已过期的 LOCKED 座位，
 * 释放回 FREE 并取消对应的未支付订单，余位立即可被其他家长购买。
 *
 * <p>已收款的座位处于 SOLD，不会被这里扫到；条件更新保证多实例 / 多线程重复跑也幂等。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ShopSeatReleaseJob {

    private final ShopSeatService shopSeatService;

    @Scheduled(cron = "0 * * * * ?")
    public void scheduled() {
        run();
    }

    public Map<String, Object> run() {
        try {
            Map<String, Object> result = shopSeatService.releaseExpired();
            Object released = result.get("released");
            if (released instanceof Number number && number.intValue() > 0) {
                log.info("shop seat release: {}", result);
            }
            return result;
        } catch (Exception e) {
            log.warn("shop seat release failed: {}", e.getMessage());
            return Map.of("error", e.getMessage() == null ? "释放失败" : e.getMessage());
        }
    }
}
