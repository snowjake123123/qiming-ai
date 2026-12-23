package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;

/**
 * AI 额度与成本管控：额度账户冻结字段、功能计费/授权字段、四级额度规则、临时提额与冻结结算流水表
 */
@Slf4j
@Component
@Order(77)
@RequiredArgsConstructor
public class QuotaControlSchemaMigration implements ApplicationRunner {

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        // 1. 账户与功能规则补充字段（先加列，再建新表）
        addColumnIfMissing("ai_quota", "frozen",
                "ALTER TABLE ai_quota ADD COLUMN frozen INT DEFAULT 0");
        addColumnIfMissing("ai_credit_rule", "billing_mode",
                "ALTER TABLE ai_credit_rule ADD COLUMN billing_mode VARCHAR(20) DEFAULT 'PER_CALL'");
        addColumnIfMissing("ai_credit_rule", "high_cost",
                "ALTER TABLE ai_credit_rule ADD COLUMN high_cost INT DEFAULT 0");
        addColumnIfMissing("ai_credit_rule", "authorized_roles",
                "ALTER TABLE ai_credit_rule ADD COLUMN authorized_roles VARCHAR(300)");
        addColumnIfMissing("mkt_clone_video", "hold_id",
                "ALTER TABLE mkt_clone_video ADD COLUMN hold_id BIGINT");
        backfill();

        // 2. 四级额度规则
        createQuietly("CREATE TABLE IF NOT EXISTS ai_quota_rule ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "scope_type VARCHAR(16) NOT NULL,"
                + "scope_key VARCHAR(64) NOT NULL,"
                + "period VARCHAR(8) NOT NULL,"
                + "limit_credits INT DEFAULT 0,"
                + "enabled INT DEFAULT 1,"
                + "note VARCHAR(200),"
                + "updated_by BIGINT,"
                + "updated_at DATETIME)");
        // 3. 临时提额
        createQuietly("CREATE TABLE IF NOT EXISTS ai_quota_grant ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "scope_type VARCHAR(16) NOT NULL,"
                + "scope_key VARCHAR(64) NOT NULL,"
                + "credits INT DEFAULT 0,"
                + "reason VARCHAR(200),"
                + "expires_at DATETIME,"
                + "created_by BIGINT,"
                + "created_at DATETIME,"
                + "revoked INT DEFAULT 0,"
                + "revoked_at DATETIME)");
        // 4. 冻结 / 结算 / 退回 / 拒绝流水
        createQuietly("CREATE TABLE IF NOT EXISTS ai_quota_ledger ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "user_id BIGINT,"
                + "user_name VARCHAR(80),"
                + "role VARCHAR(40),"
                + "campus_id BIGINT,"
                + "action VARCHAR(60) NOT NULL,"
                + "billing_mode VARCHAR(20),"
                + "quantity DECIMAL(12,2) DEFAULT 0,"
                + "unit_price INT DEFAULT 0,"
                + "estimated_credits INT DEFAULT 0,"
                + "actual_quantity DECIMAL(12,2),"
                + "final_credits INT,"
                + "status VARCHAR(16) NOT NULL,"
                + "biz_type VARCHAR(40),"
                + "biz_id BIGINT,"
                + "model VARCHAR(80),"
                + "prompt_tokens INT DEFAULT 0,"
                + "completion_tokens INT DEFAULT 0,"
                + "note VARCHAR(300),"
                + "reason VARCHAR(300),"
                + "created_at DATETIME,"
                + "settled_at DATETIME,"
                + "updated_at DATETIME)");

        createIndex("CREATE INDEX IF NOT EXISTS idx_quota_rule_org ON ai_quota_rule (org_id, scope_type, scope_key, period)");
        createIndex("CREATE INDEX IF NOT EXISTS idx_quota_grant_org ON ai_quota_grant (org_id, scope_type, scope_key)");
        createIndex("CREATE INDEX IF NOT EXISTS idx_quota_ledger_org ON ai_quota_ledger (org_id, id)");
        createIndex("CREATE INDEX IF NOT EXISTS idx_quota_ledger_user ON ai_quota_ledger (org_id, user_id, created_at)");
        createIndex("CREATE INDEX IF NOT EXISTS idx_quota_ledger_status ON ai_quota_ledger (org_id, status, created_at)");
        log.info("quota control schema ready");
    }

    private void backfill() {
        try {
            jdbcTemplate.update("UPDATE ai_quota SET frozen = 0 WHERE frozen IS NULL");
            jdbcTemplate.update("UPDATE ai_credit_rule SET billing_mode = 'PER_CALL' WHERE billing_mode IS NULL OR billing_mode = ''");
            jdbcTemplate.update("UPDATE ai_credit_rule SET high_cost = 0 WHERE high_cost IS NULL");
        } catch (Exception e) {
            log.debug("quota control backfill skipped: {}", e.getMessage());
        }
    }

    private void addColumnIfMissing(String table, String column, String ddl) {
        if (!existsTable(table) || existsColumn(table, column)) {
            return;
        }
        try {
            jdbcTemplate.execute(ddl);
            log.info("quota control schema: {}.{} added", table, column);
        } catch (Exception e) {
            log.warn("quota control schema: {}.{} add failed: {}", table, column, e.getMessage());
        }
    }

    private void createQuietly(String ddl) {
        try {
            jdbcTemplate.execute(ddl);
        } catch (Exception e) {
            log.warn("quota control schema create failed: {}", e.getMessage());
        }
    }

    private void createIndex(String ddl) {
        try {
            jdbcTemplate.execute(ddl);
        } catch (Exception e) {
            log.debug("quota control index skipped: {}", e.getMessage());
        }
    }

    private boolean existsTable(String table) {
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();
            try (ResultSet rs = meta.getTables(connection.getCatalog(), null, "%", new String[]{"TABLE"})) {
                while (rs.next()) {
                    if (table.equalsIgnoreCase(rs.getString("TABLE_NAME"))) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean existsColumn(String table, String column) {
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();
            try (ResultSet rs = meta.getColumns(connection.getCatalog(), null, "%", "%")) {
                while (rs.next()) {
                    String t = rs.getString("TABLE_NAME");
                    String c = rs.getString("COLUMN_NAME");
                    if (t != null && c != null && t.equalsIgnoreCase(table) && c.equalsIgnoreCase(column)) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }
}
