package com.qiming.ai.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.entity.Org;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.service.PayrollService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.YearMonth;
import java.util.List;

/**
 * 每月 1 号按当前规则预生成上个月课酬，校长到「教师课酬」页只需复核确认。
 * 已确认的月份不会被覆盖（生成逻辑内部跳过并记录原因）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PayrollMonthlyJob {

    private final OrgMapper orgMapper;
    private final PayrollService payrollService;

    @Scheduled(cron = "0 20 2 1 * ?")
    public void run() {
        String month = YearMonth.now().minusMonths(1).toString();
        List<Org> orgs = orgMapper.selectList(new LambdaQueryWrapper<Org>());
        for (Org org : orgs) {
            if (org.getStatus() != null && "DISABLED".equalsIgnoreCase(org.getStatus())) {
                continue;
            }
            try {
                // 自动生成不记录操作人，页面上仍能看到是谁最后复核的
                payrollService.generate(org.getId(), null, month);
            } catch (Exception e) {
                log.warn("payroll generate failed org={} month={}: {}", org.getId(), month, e.getMessage());
            }
        }
    }
}
