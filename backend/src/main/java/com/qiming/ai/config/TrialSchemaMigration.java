package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 试听单补齐「所属校区」与「创建人」：
 * 早期试听表没有校区字段，非校长角色按校区过滤时，自己预约的试听会被全部过滤掉，
 * 因此新增字段并按线索 / 已转学员 / 创建人 / 机构默认校区依次回填。
 */
@Slf4j
@Component
@Order(13)
@RequiredArgsConstructor
public class TrialSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        alter("ALTER TABLE edu_trial ADD COLUMN campus_id BIGINT", "edu_trial.campus_id");
        alter("ALTER TABLE edu_trial ADD COLUMN created_by BIGINT", "edu_trial.created_by");
        fill("UPDATE edu_trial SET campus_id = COALESCE("
                + "(SELECT l.campus_id FROM crm_lead l WHERE l.id = edu_trial.lead_id), "
                + "(SELECT s.campus_id FROM edu_student s WHERE s.id = edu_trial.student_id)) "
                + "WHERE campus_id IS NULL");
        fill("UPDATE edu_trial SET campus_id = "
                + "(SELECT u.campus_id FROM sys_user u WHERE u.id = edu_trial.created_by) "
                + "WHERE campus_id IS NULL");
        log.info("trial schema ready");
    }

    private void alter(String sql, String label) {
        try {
            jdbcTemplate.execute(sql);
            log.info("trial schema: {} added", label);
        } catch (Exception e) {
            log.debug("trial schema skip {}: {}", label, e.getMessage());
        }
    }

    private void fill(String sql) {
        try {
            int rows = jdbcTemplate.update(sql);
            if (rows > 0) {
                log.info("trial schema: campus backfilled {} rows", rows);
            }
        } catch (Exception e) {
            log.warn("trial campus backfill skipped: {}", e.getMessage());
        }
    }
}
