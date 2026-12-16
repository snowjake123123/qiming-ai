package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 历史 GIFT 补发（规格第三节）：批次表、明细表与课时流水的来源字段。
 *
 * <p>三重幂等：{@code uk_backfill_ledger} 唯一键、执行前重算缺口、课包条件更新。
 * 流水补记 {@code GIFT_BACKFILL}，不新增台账行，避免赠课成本双计。</p>
 *
 * 回滚（人工执行）：DROP TABLE edu_gift_backfill_item / edu_gift_backfill_run；
 * ALTER TABLE edu_lesson_hour_log DROP COLUMN order_id, ref_type, ref_id。
 */
@Slf4j
@Component
@Order(68)
@RequiredArgsConstructor
public class GiftBackfillSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        addHourLogColumn("order_id", "BIGINT");
        addHourLogColumn("ref_type", "VARCHAR(32)");
        addHourLogColumn("ref_id", "BIGINT");
        createRunTable();
        createItemTable();
        try {
            // MySQL 不支持 CREATE INDEX IF NOT EXISTS，重复创建由异常分支忽略
            jdbcTemplate.execute("CREATE INDEX idx_backfill_item_run ON edu_gift_backfill_item (run_id)");
        } catch (Exception e) {
            log.debug("idx_backfill_item_run skipped: {}", e.getMessage());
        }
        log.info("gift backfill schema ready");
    }

    private void createRunTable() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS edu_gift_backfill_run ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT,"
                    + "batch_no VARCHAR(32) NOT NULL,"
                    + "mode VARCHAR(10) NOT NULL,"
                    + "total_count INT NOT NULL DEFAULT 0,"
                    + "success_count INT NOT NULL DEFAULT 0,"
                    + "skip_count INT NOT NULL DEFAULT 0,"
                    + "fail_count INT NOT NULL DEFAULT 0,"
                    + "operator_id BIGINT NOT NULL,"
                    + "reason VARCHAR(200),"
                    + "created_at DATETIME NOT NULL,"
                    + "CONSTRAINT uk_backfill_batch UNIQUE (batch_no))");
        } catch (Exception e) {
            log.debug("edu_gift_backfill_run exists: {}", e.getMessage());
        }
    }

    private void createItemTable() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS edu_gift_backfill_item ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "run_id BIGINT NOT NULL,"
                    + "org_id BIGINT NOT NULL,"
                    + "order_id BIGINT NOT NULL,"
                    + "ledger_id BIGINT NOT NULL,"
                    + "lessons INT NOT NULL,"
                    + "status VARCHAR(12) NOT NULL,"
                    + "message VARCHAR(200),"
                    + "created_at DATETIME NOT NULL,"
                    + "CONSTRAINT uk_backfill_ledger UNIQUE (ledger_id))");
        } catch (Exception e) {
            log.debug("edu_gift_backfill_item exists: {}", e.getMessage());
        }
    }

    private void addHourLogColumn(String column, String type) {
        try {
            jdbcTemplate.execute("ALTER TABLE edu_lesson_hour_log ADD COLUMN " + column + " " + type);
        } catch (Exception e) {
            // 列已存在
        }
    }
}
