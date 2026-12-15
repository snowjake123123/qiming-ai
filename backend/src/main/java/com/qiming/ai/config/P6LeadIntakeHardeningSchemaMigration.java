package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * P6 线索聚合加固：接收侧 IP 白名单、限频、签名校验，以及原始数据留痕与失败重放
 */
@Slf4j
@Component
@Order(38)
@RequiredArgsConstructor
public class P6LeadIntakeHardeningSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        // 接收侧安全：只允许平台固定出口 IP 推送，并按分钟限频、可选签名
        addColumn("lead_source_config", "ip_whitelist VARCHAR(500)");
        addColumn("lead_source_config", "rate_limit_per_min INT DEFAULT 0");
        addColumn("lead_source_config", "sign_secret VARCHAR(128)");
        addColumn("lead_source_config", "require_sign INT DEFAULT 0");

        // 原始登记：推送内容先落库，便于失败排查与重放，不依赖日志截断
        alter("CREATE TABLE IF NOT EXISTS lead_intake_raw ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT,"
                + "config_id BIGINT,"
                + "platform_lead_id VARCHAR(120),"
                + "status VARCHAR(20),"
                + "payload TEXT,"
                + "error VARCHAR(300),"
                + "lead_id BIGINT,"
                + "ip VARCHAR(64),"
                + "created_at DATETIME)");

        alter("CREATE INDEX IF NOT EXISTS idx_lead_intake_raw_config "
                + "ON lead_intake_raw (config_id, id)");
        log.info("p6 lead intake hardening schema ready");
    }

    /**
     * H2 支持 ADD COLUMN IF NOT EXISTS，MySQL 不支持，失败后退回普通写法，靠报错保证幂等
     */
    private void addColumn(String table, String definition) {
        try {
            jdbcTemplate.execute("ALTER TABLE " + table + " ADD COLUMN IF NOT EXISTS " + definition);
        } catch (Exception e) {
            try {
                jdbcTemplate.execute("ALTER TABLE " + table + " ADD COLUMN " + definition);
            } catch (Exception ignored) {
                log.debug("p6 column exists: {} {}", table, definition);
            }
        }
    }

    private void alter(String sql) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception e) {
            String fallback = sql.replace("CREATE INDEX IF NOT EXISTS", "CREATE INDEX");
            try {
                jdbcTemplate.execute(fallback);
            } catch (Exception ignored) {
                log.debug("p6 alter skipped: {}", ignored.getMessage());
            }
        }
    }
}
