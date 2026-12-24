package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 线索历史手机号：crm_lead.phone_history 存 JSON 号码列表（H2 / MySQL 通用，幂等）
 */
@Slf4j
@Component
@Order(87)
@RequiredArgsConstructor
public class LeadPhoneHistorySchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        // H2 支持 ADD COLUMN IF NOT EXISTS，MySQL 不支持，退回普通写法靠报错保证幂等
        try {
            jdbcTemplate.execute("ALTER TABLE crm_lead ADD COLUMN IF NOT EXISTS phone_history TEXT");
        } catch (Exception e) {
            try {
                jdbcTemplate.execute("ALTER TABLE crm_lead ADD COLUMN phone_history TEXT");
            } catch (Exception ignored) {
                log.debug("crm_lead.phone_history already exists");
            }
        }
        // 渠道活码 / 企微客户等来源名称带渠道名，原 VARCHAR(16) 会插入失败，统一放宽到 100
        try {
            jdbcTemplate.execute("ALTER TABLE crm_lead ALTER COLUMN source VARCHAR(100)");
        } catch (Exception e) {
            try {
                jdbcTemplate.execute("ALTER TABLE crm_lead MODIFY COLUMN source VARCHAR(100) NOT NULL");
            } catch (Exception ignored) {
                log.debug("crm_lead.source length already widened");
            }
        }
        log.info("lead phone history schema ready");
    }
}
