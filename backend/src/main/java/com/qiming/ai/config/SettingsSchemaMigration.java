package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 系统设置与公海流转记录：org_setting、lead_claim_log
 */
@Slf4j
@Component
@Order(5)
@RequiredArgsConstructor
public class SettingsSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        createQuietly("CREATE TABLE IF NOT EXISTS org_setting ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "setting_key VARCHAR(64) NOT NULL,"
                + "setting_value VARCHAR(500),"
                + "updated_at DATETIME)");
        createQuietly("CREATE TABLE IF NOT EXISTS lead_claim_log ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "lead_id BIGINT NOT NULL,"
                + "user_id BIGINT,"
                + "action VARCHAR(16),"
                + "remark VARCHAR(200),"
                + "created_at DATETIME)");
        log.info("settings schema ready");
    }

    private void createQuietly(String ddl) {
        try {
            jdbcTemplate.execute(ddl);
        } catch (Exception e) {
            log.warn("settings schema create failed: {}", e.getMessage());
        }
    }
}
