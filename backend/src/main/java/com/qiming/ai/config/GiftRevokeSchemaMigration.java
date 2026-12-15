package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 赠课撤销：台账增加冲销字段（保留原发放行），并新建撤销申请表。
 * 迁移幂等：列 / 表 / 索引已存在只打 INFO，不报错，H2 与 MySQL 都能重复执行。
 */
@Slf4j
@Component
@Order(63)
@RequiredArgsConstructor
public class GiftRevokeSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        boolean changed = false;
        changed |= addColumn("revoked_lessons INT NOT NULL DEFAULT 0");
        changed |= addColumn("revoked_cost DECIMAL(12,2) NOT NULL DEFAULT 0");
        changed |= addColumn("revoked_at DATETIME NULL");
        changed |= addColumn("revoked_by BIGINT NULL");
        changed |= addColumn("revoke_reason VARCHAR(200) NULL");
        changed |= addColumn("last_revoke_id BIGINT NULL");
        createTable();
        createIndex();
        if (changed) {
            log.info("gift revoke schema ready, ledger columns added");
        } else {
            log.info("gift revoke schema ready, ledger columns already exist");
        }
    }

    /** 返回是否真的新增了列，用于输出「已加列 / 已存在」两种 INFO 日志 */
    private boolean addColumn(String definition) {
        try {
            jdbcTemplate.execute("ALTER TABLE edu_gift_ledger ADD COLUMN " + definition);
            return true;
        } catch (Exception e) {
            log.info("gift ledger column exists: {}", definition.split(" ")[0]);
            return false;
        }
    }

    private void createTable() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS edu_gift_revoke ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "campus_id BIGINT NULL,"
                    + "order_id BIGINT NOT NULL,"
                    + "student_id BIGINT NULL,"
                    + "ledger_id BIGINT NOT NULL,"
                    + "lessons INT NOT NULL,"
                    + "standard_unit_price DECIMAL(12,2) NOT NULL,"
                    + "cost_amount DECIMAL(12,2) NOT NULL,"
                    + "reason VARCHAR(200) NOT NULL,"
                    + "status VARCHAR(20) NOT NULL DEFAULT 'PENDING',"
                    + "pending_flag TINYINT NULL,"
                    + "contract_action VARCHAR(20) NULL,"
                    + "contract_id BIGINT NULL,"
                    + "lessons_before INT NOT NULL,"
                    + "lessons_after INT NOT NULL,"
                    + "applied_by BIGINT NOT NULL,"
                    + "applied_at DATETIME NOT NULL,"
                    + "reviewed_by BIGINT NULL,"
                    + "reviewed_at DATETIME NULL,"
                    + "review_remark VARCHAR(200) NULL,"
                    + "created_at DATETIME NOT NULL,"
                    + "updated_at DATETIME NOT NULL,"
                    + "CONSTRAINT uk_gift_revoke_pending UNIQUE (order_id, pending_flag))");
        } catch (Exception e) {
            log.info("gift revoke table exists: {}", e.getMessage());
        }
    }

    private void createIndex() {
        try {
            jdbcTemplate.execute("CREATE INDEX idx_gift_revoke_org ON edu_gift_revoke (org_id, status, applied_at)");
        } catch (Exception e) {
            log.info("gift revoke index exists");
        }
    }
}
