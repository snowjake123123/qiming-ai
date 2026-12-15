package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * P2 过程管理：企微会话 AI 质检、风险词与销售话术库
 */
@Slf4j
@Component
@Order(34)
@RequiredArgsConstructor
public class P2QualityScriptSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS sys_risk_word ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "word VARCHAR(60) NOT NULL,"
                    + "category VARCHAR(30),"
                    + "level VARCHAR(10),"
                    + "action VARCHAR(20),"
                    + "enabled INT DEFAULT 1,"
                    + "created_at DATETIME)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS sys_script ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "category VARCHAR(30),"
                    + "title VARCHAR(120),"
                    + "content TEXT,"
                    + "tags VARCHAR(200),"
                    + "scene VARCHAR(40),"
                    + "use_count INT DEFAULT 0,"
                    + "enabled INT DEFAULT 1,"
                    + "created_by BIGINT,"
                    + "created_at DATETIME,"
                    + "updated_at DATETIME)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS wecom_quality_check ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "external_user_id VARCHAR(120),"
                    + "open_kf_id VARCHAR(80),"
                    + "customer_name VARCHAR(80),"
                    + "score INT,"
                    + "grade VARCHAR(4),"
                    + "risk_json TEXT,"
                    + "issues_json TEXT,"
                    + "suggestions_json TEXT,"
                    + "summary VARCHAR(1000),"
                    + "next_action VARCHAR(300),"
                    + "message_count INT DEFAULT 0,"
                    + "source VARCHAR(20),"
                    + "checked_by BIGINT,"
                    + "checked_at DATETIME)");
        } catch (Exception e) {
            log.warn("p2 tables create failed: {}", e.getMessage());
        }

        try {
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_quality_org ON wecom_quality_check (org_id, id)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_quality_conv "
                    + "ON wecom_quality_check (org_id, external_user_id)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_script_org ON sys_script (org_id, category)");
        } catch (Exception e) {
            log.debug("p2 index skipped: {}", e.getMessage());
        }
        log.info("p2 quality & script schema ready");
    }
}
