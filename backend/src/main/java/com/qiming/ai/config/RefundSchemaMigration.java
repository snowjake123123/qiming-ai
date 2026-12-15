package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 退费审批台账：退费申请单、审批人与退款流水，供财务对账与风险留痕
 */
@Slf4j
@Component
@Order(10)
@RequiredArgsConstructor
public class RefundSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        createTable("CREATE TABLE IF NOT EXISTS edu_refund ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "order_id BIGINT NOT NULL,"
                + "order_no VARCHAR(40),"
                + "student_id BIGINT,"
                + "student_name VARCHAR(60),"
                + "amount DECIMAL(12,2) DEFAULT 0,"
                + "lessons INT DEFAULT 0,"
                + "reason VARCHAR(500),"
                + "status VARCHAR(16) DEFAULT 'PENDING',"
                + "refund_method VARCHAR(20),"
                + "refund_no VARCHAR(80),"
                + "applicant_id BIGINT,"
                + "reviewer_id BIGINT,"
                + "review_remark VARCHAR(500),"
                + "reviewed_at DATETIME,"
                + "created_at DATETIME)");
        createIndex("CREATE INDEX idx_refund_org ON edu_refund (org_id, status, created_at)");
        // 申请金额与审批金额分开留痕：审批时可改金额，不能覆盖顾问最初提交的数字
        addColumn("applied_amount DECIMAL(12,2)");
        addColumn("approved_amount DECIMAL(12,2)");
        try {
            jdbcTemplate.update("UPDATE edu_refund SET applied_amount = amount WHERE applied_amount IS NULL");
            jdbcTemplate.update("UPDATE edu_refund SET approved_amount = amount "
                    + "WHERE approved_amount IS NULL AND status = 'DONE'");
        } catch (Exception e) {
            log.warn("refund amount backfill skipped: {}", e.getMessage());
        }
        log.info("refund schema ready");
    }

    private void addColumn(String definition) {
        try {
            jdbcTemplate.execute("ALTER TABLE edu_refund ADD COLUMN " + definition);
        } catch (Exception e) {
            log.debug("refund column exists: {}", definition);
        }
    }

    private void createTable(String ddl) {
        try {
            jdbcTemplate.execute(ddl);
        } catch (Exception e) {
            log.warn("refund schema create failed: {}", e.getMessage());
        }
    }

    private void createIndex(String ddl) {
        try {
            jdbcTemplate.execute(ddl);
        } catch (Exception e) {
            log.debug("refund index skipped: {}", e.getMessage());
        }
    }
}
