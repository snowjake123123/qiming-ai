package com.qiming.ai.job;

import com.qiming.ai.service.PayOrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 支付补偿任务（规格 1.4.5）：每 2 分钟主动查一次 PREPAID 单（最多 5 轮），
 * 同时关闭超过 2 小时的预支付单并释放座位。
 * 回调丢失时业务状态能在 2 分钟内补齐（W8）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PayCompensateJob {

    private final PayOrderService payOrderService;
    private final com.qiming.ai.service.PayRefundService payRefundService;

    @Scheduled(cron = "0 */2 * * * ?")
    public void scheduled() {
        run();
    }

    public Map<String, Object> run() {
        try {
            Map<String, Object> compensate = payOrderService.compensate();
            Map<String, Object> expired = payOrderService.expirePrepaid();
            Map<String, Object> refundCompensate = payRefundService.compensate();
            int abnormal = payRefundService.markAbnormal();
            if (number(compensate.get("fixed")) > 0 || number(expired.get("closed")) > 0 || abnormal > 0
                    || number(refundCompensate.get("fixed")) > 0 || number(refundCompensate.get("recovered")) > 0) {
                log.info("pay compensate: {} expired: {} refunds: {} abnormalRefunds: {}",
                        compensate, expired, refundCompensate, abnormal);
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("compensate", compensate);
            result.put("expired", expired);
            result.put("refundCompensate", refundCompensate);
            result.put("abnormalRefunds", abnormal);
            return result;
        } catch (Exception e) {
            log.warn("pay compensate failed: {}", e.getMessage());
            return Map.of("error", e.getMessage() == null ? "补偿任务失败" : e.getMessage());
        }
    }

    private int number(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }
}
