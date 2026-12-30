package com.qiming.ai.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.entity.PayReconcileBatch;
import com.qiming.ai.mapper.PayReconcileBatchMapper;
import com.qiming.ai.service.PayConfigService;
import com.qiming.ai.service.PayReconcileService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 自动日结（规格 1.8.1）：每分钟检查一次各机构配置的日结时间（默认次日 10:00），
 * 命中且当天还没有批次时拉 T-1 账单；重复执行不会重复建批次。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PayReconcileJob {

    private final PayConfigService payConfigService;
    private final com.qiming.ai.service.AlipayConfigService alipayConfigService;
    private final PayReconcileService payReconcileService;
    private final PayReconcileBatchMapper batchMapper;

    @Scheduled(cron = "0 * * * * ?")
    public void scheduled() {
        LocalDateTime now = LocalDateTime.now();
        // 每个校区独立商户号，日结也按校区分批执行，不跨校区合并；计划时间后 120 分钟内失败可自动重试
        for (PayConfigService.PayConfig cfg : payConfigService.reconcileCampusConfigs()) {
            if (!cfg.reconcileEnabled() || !payConfigService.cronWindowDue(cfg, now, 120)) {
                continue;
            }
            autoRun(cfg.orgId(), cfg.campusId(), now, "ALL");
        }
        // 支付宝校区账单（billType = ALIPAY）：与微信批次相互独立，互不覆盖
        for (com.qiming.ai.service.AlipayConfigService.AlipayConfig cfg : alipayConfigService.reconcileCampusConfigs()) {
            if (!cfg.reconcileEnabled() || !alipayConfigService.cronWindowDue(cfg, now, 120)) {
                continue;
            }
            autoRun(cfg.orgId(), cfg.campusId(), now, PayReconcileService.BILL_TYPE_ALIPAY);
        }
    }

    private void autoRun(Long orgId, Long campusId, LocalDateTime now, String billType) {
        LocalDate billDate = now.toLocalDate().minusDays(1);
        try {
            PayReconcileBatch existing = batchMapper.selectOne(new LambdaQueryWrapper<PayReconcileBatch>()
                    .eq(PayReconcileBatch::getOrgId, orgId)
                    .eq(PayReconcileBatch::getCampusId, campusId)
                    .eq(PayReconcileBatch::getBillDate, billDate)
                    .eq(PayReconcileBatch::getBillType, billType)
                    .last("limit 1"));
            if (existing != null) {
                if (!PayReconcileService.STATUS_FAILED.equals(existing.getStatus())) {
                    return;
                }
                // 失败批次在重试窗口内每 5 分钟重试一次，避免每分钟打爆渠道账单接口
                if (now.getMinute() % 5 != 0) {
                    return;
                }
            }
            payReconcileService.run(orgId, campusId, billDate, billType);
            log.info("pay reconcile auto run org={} campus={} date={} type={}", orgId, campusId, billDate, billType);
        } catch (Exception e) {
            log.warn("pay reconcile auto run failed org={} campus={} date={} type={}: {}",
                    orgId, campusId, billDate, billType, e.getMessage());
        }
    }
}
