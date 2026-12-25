package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 企业微信部门树与部门-校区映射（H2 / MySQL 通用，幂等）
 */
@Slf4j
@Component
@Order(87)
@RequiredArgsConstructor
public class WecomDepartmentSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS wecom_department ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "dept_id BIGINT NOT NULL,"
                    + "name VARCHAR(120),"
                    + "parent_id BIGINT DEFAULT 0,"
                    + "order_no INT DEFAULT 0,"
                    + "campus_id BIGINT,"
                    + "mapped_at DATETIME,"
                    + "synced_at DATETIME,"
                    + "created_at DATETIME,"
                    + "updated_at DATETIME,"
                    + "CONSTRAINT uk_wecom_department UNIQUE (org_id, dept_id))");
            try {
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_wecom_department_org ON wecom_department (org_id, parent_id)");
            } catch (Exception ignored) {
                // 索引失败不影响建表
            }
            log.info("wecom department schema ready");
        } catch (Exception e) {
            log.warn("wecom department schema create failed: {}", e.getMessage());
        }
    }
}
