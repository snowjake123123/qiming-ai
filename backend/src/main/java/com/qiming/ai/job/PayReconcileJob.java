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
    private final PayReconcileService payReconcileService;
    private final PayReconcileBatchMapper batchMapper;

    @Scheduled(cron = "0 * * * * ?")
    public void scheduled() {
        LocalDateTime now = LocalDateTime.now();
        // 每个校区独立商户号，日结也按校区分批执行，不跨校区合并
        for (PayConfigService.PayConfig cfg : payConfigService.reconcileCampusConfigs()) {
            if (!cfg.reconcileEnabled() || !payConfigService.cronDue(cfg, now)) {
                continue;
            }
            Long orgId = cfg.orgId();
            Long campusId = cfg.campusId();
            LocalDate billDate = now.toLocalDate().minusDays(1);
            try {
                Long exists = batchMapper.selectCount(new LambdaQueryWrapper<PayReconcileBatch>()
                        .eq(PayReconcileBatch::getOrgId, orgId)
                        .eq(PayReconcileBatch::getCampusId, campusId)
                        .eq(PayReconcileBatch::getBillDate, billDate)
                        .eq(PayReconcileBatch::getBillType, "ALL"));
                if (exists != null && exists > 0) {
                    continue;
                }
                payReconcileService.run(orgId, campusId, billDate, "ALL");
                log.info("pay reconcile auto run org={} campus={} date={}", orgId, campusId, billDate);
            } catch (Exception e) {
                log.warn("pay reconcile auto run failed org={} campus={} date={}: {}",
                        orgId, campusId, billDate, e.getMessage());
            }
        }
    }
}
