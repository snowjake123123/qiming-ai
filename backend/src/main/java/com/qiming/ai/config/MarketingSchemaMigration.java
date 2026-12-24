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
import java.util.List;

/**
 * 营销子系统增量结构：公海认领、意向曲线、渠道活码、礼品与体验课
 */
@Slf4j
@Component
@Order(4)
@RequiredArgsConstructor
public class MarketingSchemaMigration implements ApplicationRunner {

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;

    private record Column(String table, String name, String ddl) {
    }

    @Override
    public void run(ApplicationArguments args) {
        createTables();
        List<Column> columns = List.of(
                new Column("crm_lead", "external_user_id", "ALTER TABLE crm_lead ADD COLUMN external_user_id VARCHAR(80)"),
                new Column("crm_lead", "channel_code", "ALTER TABLE crm_lead ADD COLUMN channel_code VARCHAR(64)"),
                new Column("crm_lead", "claimed_at", "ALTER TABLE crm_lead ADD COLUMN claimed_at DATETIME"),
                new Column("crm_lead", "intent_score", "ALTER TABLE crm_lead ADD COLUMN intent_score INT DEFAULT 0"),
                new Column("crm_lead", "profile_json", "ALTER TABLE crm_lead ADD COLUMN profile_json TEXT"),
                new Column("mkt_channel", "open_kf_id", "ALTER TABLE mkt_channel ADD COLUMN open_kf_id VARCHAR(64)"),
                new Column("mkt_channel", "contact_type", "ALTER TABLE mkt_channel ADD COLUMN contact_type VARCHAR(24) DEFAULT 'KF'"),
                new Column("mkt_channel", "contact_way_config_id", "ALTER TABLE mkt_channel ADD COLUMN contact_way_config_id VARCHAR(128)"),
                new Column("mkt_channel", "staff_user_ids", "ALTER TABLE mkt_channel ADD COLUMN staff_user_ids VARCHAR(1000)"),
                new Column("mkt_channel", "welcome_text", "ALTER TABLE mkt_channel ADD COLUMN welcome_text VARCHAR(500)"),
                new Column("mkt_channel", "welcome_link", "ALTER TABLE mkt_channel ADD COLUMN welcome_link VARCHAR(500)")
        );
        for (Column column : columns) {
            if (!existsTable(column.table()) || existsColumn(column.table(), column.name())) {
                continue;
            }
            try {
                jdbcTemplate.execute(column.ddl());
                log.info("marketing schema: {}.{} added", column.table(), column.name());
            } catch (Exception e) {
                log.debug("marketing schema skip {}.{}: {}", column.table(), column.name(), e.getMessage());
            }
        }
        backfillIntentScore();
        log.info("marketing schema ready");
    }

    /**
     * 老线索没有意向分，按人工等级补一个初值，避免列表全是 0 分
     */
    private void backfillIntentScore() {
        try {
            jdbcTemplate.update("UPDATE crm_lead SET intent_score = "
                    + "CASE intent_level WHEN 'A' THEN 80 WHEN 'B' THEN 65 WHEN 'D' THEN 25 ELSE 45 END "
                    + "WHERE intent_score IS NULL OR intent_score = 0");
        } catch (Exception e) {
            log.debug("intent score backfill skipped: {}", e.getMessage());
        }
    }

    private void createTables() {
        createQuietly("CREATE TABLE IF NOT EXISTS lead_intent_log ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "lead_id BIGINT NOT NULL,"
                + "score INT DEFAULT 0,"
                + "level VARCHAR(8),"
                + "reason VARCHAR(500),"
                + "source VARCHAR(24) DEFAULT 'RULE',"
                + "created_at DATETIME)");
        createQuietly("CREATE TABLE IF NOT EXISTS mkt_channel ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "name VARCHAR(64) NOT NULL,"
                + "code VARCHAR(64) NOT NULL,"
                + "type VARCHAR(16) DEFAULT 'QR',"
                + "scene VARCHAR(64),"
                + "owner_id BIGINT,"
                + "qr_url VARCHAR(500),"
                + "scan_count INT DEFAULT 0,"
                + "lead_count INT DEFAULT 0,"
                + "signed_count INT DEFAULT 0,"
                + "status VARCHAR(16) DEFAULT 'ACTIVE',"
                + "created_at DATETIME)");
        createQuietly("CREATE TABLE IF NOT EXISTS mkt_gift ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "name VARCHAR(80) NOT NULL,"
                + "type VARCHAR(24) DEFAULT 'GIFT',"
                + "value_text VARCHAR(120),"
                + "stock INT DEFAULT 0,"
                + "description VARCHAR(500),"
                + "status VARCHAR(16) DEFAULT 'ACTIVE',"
                + "created_at DATETIME)");
    }

    private void createQuietly(String ddl) {
        try {
            jdbcTemplate.execute(ddl);
        } catch (Exception e) {
            log.warn("marketing schema create failed: {}", e.getMessage());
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
