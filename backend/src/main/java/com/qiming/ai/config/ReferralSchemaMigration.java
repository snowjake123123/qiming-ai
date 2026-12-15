package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 老带新转介绍：推荐记录表 + 学员推荐码，历史学员自动补一个推荐码
 */
@Slf4j
@Component
@Order(12)
@RequiredArgsConstructor
public class ReferralSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        createTable("CREATE TABLE IF NOT EXISTS crm_referral ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "campus_id BIGINT,"
                + "referrer_type VARCHAR(16) DEFAULT 'STUDENT',"
                + "referrer_student_id BIGINT,"
                + "referrer_name VARCHAR(60),"
                + "referrer_phone VARCHAR(30),"
                + "friend_name VARCHAR(60),"
                + "friend_phone VARCHAR(30),"
                + "lead_id BIGINT,"
                + "student_id BIGINT,"
                + "status VARCHAR(16) DEFAULT 'PENDING',"
                + "reward_type VARCHAR(16) DEFAULT 'HOURS',"
                + "reward_hours INT DEFAULT 0,"
                + "reward_amount DECIMAL(12,2) DEFAULT 0,"
                + "reward_remark VARCHAR(500),"
                + "rewarded_at DATETIME,"
                + "remark VARCHAR(500),"
                + "created_by BIGINT,"
                + "created_at DATETIME)");
        createIndex("CREATE INDEX idx_referral_org ON crm_referral (org_id, status, created_at)");
        createIndex("CREATE INDEX idx_referral_lead ON crm_referral (lead_id)");
        addColumn("edu_student", "referral_code", "VARCHAR(20)");
        createIndex("CREATE UNIQUE INDEX uk_student_referral_code ON edu_student (referral_code)");
        backfillCodes();
        log.info("referral schema ready");
    }

    /**
     * 历史学员补推荐码：R + 学员 id，全局唯一，家长可直接分享
     */
    public void backfillCodes() {
        List<Long> ids;
        try {
            ids = jdbcTemplate.queryForList(
                    "SELECT id FROM edu_student WHERE referral_code IS NULL OR referral_code = ''", Long.class);
        } catch (Exception e) {
            log.warn("referral code backfill skipped: {}", e.getMessage());
            return;
        }
        for (Long id : ids) {
            try {
                jdbcTemplate.update("UPDATE edu_student SET referral_code = ? WHERE id = ?", "R" + id, id);
            } catch (Exception e) {
                log.debug("referral code backfill {} skipped: {}", id, e.getMessage());
            }
        }
    }

    private void createTable(String ddl) {
        try {
            jdbcTemplate.execute(ddl);
        } catch (Exception e) {
            log.warn("referral schema create failed: {}", e.getMessage());
        }
    }

    private void addColumn(String table, String column, String type) {
        try {
            jdbcTemplate.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + type);
        } catch (Exception e) {
            log.debug("referral column {}.{} skipped: {}", table, column, e.getMessage());
        }
    }

    private void createIndex(String ddl) {
        try {
            jdbcTemplate.execute(ddl);
        } catch (Exception e) {
            log.debug("referral index skipped: {}", e.getMessage());
        }
    }
}
