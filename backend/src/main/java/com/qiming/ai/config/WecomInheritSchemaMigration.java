package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 企业微信客户/客户群继承（离职继承、在职继承）批次与明细表（H2 / MySQL 通用，幂等）
 */
@Slf4j
@Component
@Order(88)
@RequiredArgsConstructor
public class WecomInheritSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS wecom_inherit_batch ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "inherit_type VARCHAR(16) DEFAULT 'RESIGNED',"
                    + "handover_userid VARCHAR(80),"
                    + "handover_staff_id BIGINT,"
                    + "handover_name VARCHAR(80),"
                    + "takeover_userid VARCHAR(80),"
                    + "takeover_staff_id BIGINT,"
                    + "takeover_name VARCHAR(80),"
                    + "status VARCHAR(20) DEFAULT 'PROCESSING',"
                    + "customer_total INT DEFAULT 0,"
                    + "customer_success INT DEFAULT 0,"
                    + "customer_waiting INT DEFAULT 0,"
                    + "customer_refused INT DEFAULT 0,"
                    + "customer_failed INT DEFAULT 0,"
                    + "group_total INT DEFAULT 0,"
                    + "group_success INT DEFAULT 0,"
                    + "group_failed INT DEFAULT 0,"
                    + "created_by BIGINT,"
                    + "created_at DATETIME,"
                    + "updated_at DATETIME)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS wecom_inherit_item ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "batch_id BIGINT NOT NULL,"
                    + "item_type VARCHAR(16) DEFAULT 'CUSTOMER',"
                    + "target_id VARCHAR(128),"
                    + "title VARCHAR(200),"
                    + "lead_id BIGINT,"
                    + "contact_id BIGINT,"
                    + "status VARCHAR(20) DEFAULT 'WAITING',"
                    + "takeover_time DATETIME,"
                    + "fail_reason VARCHAR(300),"
                    + "raw_json TEXT,"
                    + "created_at DATETIME,"
                    + "updated_at DATETIME)");
            try {
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_wecom_inherit_batch_org ON wecom_inherit_batch (org_id, id)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_wecom_inherit_item_batch ON wecom_inherit_item (batch_id)");
            } catch (Exception ignored) {
                // 索引失败不影响建表
            }
            log.info("wecom inherit schema ready");
        } catch (Exception e) {
            log.warn("wecom inherit schema create failed: {}", e.getMessage());
        }
    }
}
