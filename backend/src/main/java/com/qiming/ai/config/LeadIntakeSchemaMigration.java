package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 线索聚合：平台接入配置与推送日志
 */
@Slf4j
@Component
@Order(7)
@RequiredArgsConstructor
public class LeadIntakeSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        exec("CREATE TABLE IF NOT EXISTS lead_source_config ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "name VARCHAR(80) NOT NULL,"
                + "platform VARCHAR(32),"
                + "rule_code VARCHAR(48),"
                + "token VARCHAR(64),"
                + "import_pool VARCHAR(16),"
                + "owner_id BIGINT,"
                + "default_source VARCHAR(60),"
                + "channel_code VARCHAR(64),"
                + "field_mapping TEXT,"
                + "remark VARCHAR(200),"
                + "enabled INT DEFAULT 1,"
                + "received_count INT DEFAULT 0,"
                + "last_receive_at DATETIME,"
                + "last_result VARCHAR(16),"
                + "last_message VARCHAR(200),"
                + "created_at DATETIME)");
        exec("CREATE TABLE IF NOT EXISTS lead_intake_log ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "config_id BIGINT,"
                + "platform_lead_id VARCHAR(120),"
                + "name VARCHAR(80),"
                + "phone VARCHAR(40),"
                + "status VARCHAR(16),"
                + "message VARCHAR(300),"
                + "payload TEXT,"
                + "lead_id BIGINT,"
                + "ip VARCHAR(64),"
                + "created_at DATETIME)");
        try {
            jdbcTemplate.execute("CREATE UNIQUE INDEX uk_lead_source_rule ON lead_source_config (rule_code)");
        } catch (Exception ignore) {
            // 索引已存在
        }
        log.info("lead intake schema ready");
    }

    private void exec(String sql) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception e) {
            log.warn("lead intake schema failed: {}", e.getMessage());
        }
    }
}
