package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

/**
 * 月结锁定与退费归属期：建月结表 / 日志表，给退费单补 entry_month / source_month / is_adjustment，
 * 并把历史退费按订单创建月回填。所有 DDL 幂等，H2 与 MySQL 通用。
 */
@Slf4j
@Component
@Order(64)
@RequiredArgsConstructor
public class MonthCloseSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        createTable("CREATE TABLE IF NOT EXISTS edu_month_close ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "`month` CHAR(7) NOT NULL,"
                + "status VARCHAR(10) NOT NULL,"
                + "gross_received DECIMAL(14,2) NOT NULL DEFAULT 0,"
                + "refunded DECIMAL(14,2) NOT NULL DEFAULT 0,"
                + "net_received DECIMAL(14,2) NOT NULL DEFAULT 0,"
                + "order_count INT NOT NULL DEFAULT 0,"
                + "snapshot_json TEXT NULL,"
                + "locked_by BIGINT NULL,"
                + "locked_at DATETIME NULL,"
                + "unlock_reason VARCHAR(200) NULL,"
                + "unlocked_by BIGINT NULL,"
                + "unlocked_at DATETIME NULL,"
                + "relock_count INT NOT NULL DEFAULT 0,"
                + "created_at DATETIME NOT NULL,"
                + "updated_at DATETIME NOT NULL,"
                + "CONSTRAINT uk_month_close UNIQUE (org_id, `month`))");
        createTable("CREATE TABLE IF NOT EXISTS edu_month_close_log ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "`month` CHAR(7) NOT NULL,"
                + "action VARCHAR(10) NOT NULL,"
                + "operator_id BIGINT NOT NULL,"
                + "reason VARCHAR(200) NULL,"
                + "snapshot_json TEXT NULL,"
                + "created_at DATETIME NOT NULL)");
        createIndex("CREATE INDEX idx_month_close_log ON edu_month_close_log (org_id, `month`, created_at)");
        addRefundColumn("entry_month CHAR(7) NULL");
        addRefundColumn("source_month CHAR(7) NULL");
        addRefundColumn("is_adjustment TINYINT NOT NULL DEFAULT 0");
        backfillRefundMonths();
        log.info("month close schema ready");
    }

    private void addRefundColumn(String definition) {
        try {
            jdbcTemplate.execute("ALTER TABLE edu_refund ADD COLUMN " + definition);
        } catch (Exception e) {
            log.info("refund attribution column exists: {}", definition.split(" ")[0]);
        }
    }

    /**
     * 历史退费按订单创建月回填业务归属月；未锁定的历史单视为正常月度入账
     */
    private void backfillRefundMonths() {
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT r.id, o.created_at FROM edu_refund r JOIN edu_order o ON o.id = r.order_id "
                            + "WHERE r.source_month IS NULL");
            for (Map<String, Object> row : rows) {
                Object createdAt = row.get("created_at");
                String month = createdAt instanceof Timestamp ts
                        ? YearMonth.from(ts.toLocalDateTime()).toString()
                        : YearMonth.from(LocalDateTime.now()).toString();
                jdbcTemplate.update("UPDATE edu_refund SET source_month = ?, entry_month = ? "
                        + "WHERE id = ? AND source_month IS NULL", month, month, row.get("id"));
            }
            if (!rows.isEmpty()) {
                log.info("refund attribution backfilled: {}", rows.size());
            }
        } catch (Exception e) {
            log.warn("refund attribution backfill skipped: {}", e.getMessage());
        }
    }

    private void createTable(String ddl) {
        try {
            jdbcTemplate.execute(ddl);
        } catch (Exception e) {
            log.info("month close table exists: {}", e.getMessage());
        }
    }

    private void createIndex(String ddl) {
        try {
            jdbcTemplate.execute(ddl);
        } catch (Exception e) {
            log.info("month close index exists");
        }
    }
}
