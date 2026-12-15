package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * P3 商业化：AI 积分明细、扣分规则、充值赠送、套餐与功能开关
 */
@Slf4j
@Component
@Order(33)
@RequiredArgsConstructor
public class P3CreditPackageSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        // 额度上区分「套餐月额度」与「充值赠送余额」，余额预警只提醒一次
        alter("ALTER TABLE ai_quota ADD COLUMN bonus INT DEFAULT 0");
        alter("ALTER TABLE ai_quota ADD COLUMN alert_stage INT DEFAULT 0");

        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS ai_credit_rule ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "action VARCHAR(60) NOT NULL,"
                    + "name VARCHAR(80),"
                    + "credits INT DEFAULT 1,"
                    + "description VARCHAR(300),"
                    + "enabled INT DEFAULT 1,"
                    + "updated_at DATETIME)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS ai_credit_log ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "user_id BIGINT,"
                    + "action VARCHAR(60),"
                    + "model VARCHAR(80),"
                    + "prompt_tokens INT DEFAULT 0,"
                    + "completion_tokens INT DEFAULT 0,"
                    + "credits INT DEFAULT 0,"
                    + "balance_after INT DEFAULT 0,"
                    + "biz_type VARCHAR(40),"
                    + "biz_id BIGINT,"
                    + "note VARCHAR(300),"
                    + "created_at DATETIME)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS ai_credit_recharge ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "type VARCHAR(20),"
                    + "credits INT DEFAULT 0,"
                    + "amount DECIMAL(12,2),"
                    + "note VARCHAR(300),"
                    + "balance_after INT DEFAULT 0,"
                    + "operator_id BIGINT,"
                    + "created_at DATETIME)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS org_package ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "package_code VARCHAR(20),"
                    + "status VARCHAR(20) DEFAULT 'ACTIVE',"
                    + "start_at DATETIME,"
                    + "end_at DATETIME,"
                    + "updated_at DATETIME)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS org_feature_flag ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "feature_code VARCHAR(60) NOT NULL,"
                    + "enabled INT DEFAULT 1,"
                    + "updated_at DATETIME)");
        } catch (Exception e) {
            log.warn("p3 tables create failed: {}", e.getMessage());
        }

        try {
            // 存量企业默认旗舰版，保证老功能和服务不受套餐改造影响
            jdbcTemplate.update("INSERT INTO org_package (org_id, package_code, status, start_at, updated_at) "
                    + "SELECT o.id, 'FLAGSHIP', 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP FROM sys_org o "
                    + "WHERE NOT EXISTS (SELECT 1 FROM org_package p WHERE p.org_id = o.id)");
        } catch (Exception e) {
            log.debug("p3 package seed skipped: {}", e.getMessage());
        }

        try {
            jdbcTemplate.execute("CREATE UNIQUE INDEX IF NOT EXISTS idx_credit_rule_org_action "
                    + "ON ai_credit_rule (org_id, action)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_credit_log_org ON ai_credit_log (org_id, id)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_credit_recharge_org ON ai_credit_recharge (org_id, id)");
        } catch (Exception e) {
            log.debug("p3 index skipped: {}", e.getMessage());
        }
        log.info("p3 credit & package schema ready");
    }

    private void alter(String sql) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception e) {
            log.debug("p3 alter skipped: {}", e.getMessage());
        }
    }
}
