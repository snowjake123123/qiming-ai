package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 线索跟进任务历史数据修复。
 * <p>
 * 早期只改了线索阶段，没有同步 next_follow_date，导致：
 * 1) 已报名 / 流失的线索还挂着跟进任务；
 * 2) 释放回公海的线索仍带着旧的回访日期，个人逾期里出现「不是我的客户」；
 * 3) 已约试听、但任务日期停在约试听之前，列表显示逾期好几天；
 * 4) 新线索没有下次跟进日期，永远不进待办。
 * <p>
 * 这里只做收敛式修复：每条记录处理后不会再被重复修改，不会每天把真实逾期往后推。
 */
@Slf4j
@Component
@Order(58)
@RequiredArgsConstructor
public class LeadFollowupMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        // 1) 终态线索：跟进任务关闭
        int terminal = safeUpdate("UPDATE crm_lead SET next_follow_date = NULL "
                + "WHERE stage IN ('SIGNED', 'LOST') AND next_follow_date IS NOT NULL");
        // 2) 公海线索不承担个人逾期：清空旧日期，认领时按当天生成首响任务
        int pooled = safeUpdate("UPDATE crm_lead SET next_follow_date = NULL "
                + "WHERE owner_id IS NULL AND next_follow_date IS NOT NULL");
        // 3) 新线索还没联系过：补当天首响任务
        int fresh = safeUpdate("UPDATE crm_lead SET next_follow_date = CURRENT_DATE "
                + "WHERE owner_id IS NOT NULL AND stage = 'NEW' AND last_follow_at IS NULL "
                + "AND next_follow_date IS NULL");
        // 4) 已到店 / 试听中但任务已关闭：重新生成当天任务，避免这些学员从待办里消失
        int arrived = safeUpdate("UPDATE crm_lead SET next_follow_date = CURRENT_DATE "
                + "WHERE owner_id IS NOT NULL AND stage IN ('ARRIVED', 'TRIAL') AND next_follow_date IS NULL");
        // 5) 已联系但没有回访日期：按阶段 SLA 补 2 天后回访
        int contacted = safeUpdate("UPDATE crm_lead SET next_follow_date = DATEADD('DAY', 2, CURRENT_DATE) "
                + "WHERE owner_id IS NOT NULL AND stage = 'CONTACTED' AND next_follow_date IS NULL");
        // 6) 已约试听：任务日期对齐到最近一场仍待进行的试听
        int booked = 0;
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT l.id AS lead_id, l.next_follow_date AS next_date, MIN(t.trial_date) AS trial_date "
                            + "FROM crm_lead l JOIN edu_trial t ON t.lead_id = l.id "
                            + "WHERE l.stage = 'BOOKED' AND l.owner_id IS NOT NULL AND t.status = 'BOOKED' "
                            + "GROUP BY l.id, l.next_follow_date");
            for (Map<String, Object> row : rows) {
                Object trialValue = row.get("trial_date");
                if (trialValue == null) {
                    continue;
                }
                LocalDate trialDate = trialValue instanceof Date date
                        ? date.toLocalDate()
                        : LocalDate.parse(String.valueOf(trialValue).substring(0, 10));
                Object nextValue = row.get("next_date");
                LocalDate nextDate = nextValue == null ? null
                        : nextValue instanceof Date date ? date.toLocalDate()
                        : LocalDate.parse(String.valueOf(nextValue).substring(0, 10));
                if (trialDate.equals(nextDate)) {
                    continue;
                }
                jdbcTemplate.update("UPDATE crm_lead SET next_follow_date = ? WHERE id = ?",
                        Date.valueOf(trialDate), row.get("lead_id"));
                booked++;
            }
        } catch (Exception e) {
            log.warn("lead trial date alignment skipped: {}", e.getMessage());
        }
        if (terminal + pooled + fresh + arrived + contacted + booked > 0) {
            log.info("lead followup tasks normalized: terminal={}, public={}, fresh={}, arrived={}, contacted={}, trialAligned={}",
                    terminal, pooled, fresh, arrived, contacted, booked);
        }
    }

    private int safeUpdate(String sql) {
        try {
            return jdbcTemplate.update(sql);
        } catch (Exception e) {
            log.warn("lead followup migration skipped: {}", e.getMessage());
            return 0;
        }
    }
}
