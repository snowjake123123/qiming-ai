package com.qiming.ai.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.entity.Org;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.service.DormantLeadService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 每日沉睡客户识别：到期的自动标记并生成唤醒待办，开关打开时自动发企微/短信。
 * 不在启动时执行，避免部署当天对全机构客户批量触发触达。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DormantScanJob {

    private final OrgMapper orgMapper;
    private final DormantLeadService dormantLeadService;

    @Scheduled(cron = "0 35 8 * * ?")
    public void run() {
        List<Org> orgs = orgMapper.selectList(new LambdaQueryWrapper<Org>());
        for (Org org : orgs) {
            if (org.getStatus() != null && "DISABLED".equalsIgnoreCase(org.getStatus())) {
                continue;
            }
            try {
                dormantLeadService.scan(org.getId());
            } catch (Exception e) {
                log.warn("dormant scan failed org={}: {}", org.getId(), e.getMessage());
            }
        }
    }
}
