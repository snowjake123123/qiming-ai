package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 平台部门树 + 企微组织自动同步配置/日志（H2 / MySQL 通用，幂等）
 */
@Slf4j
@Component
@Order(89)
@RequiredArgsConstructor
public class OrgSyncSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS sys_department ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "campus_id BIGINT,"
                    + "parent_id BIGINT DEFAULT 0,"
                    + "name VARCHAR(120),"
                    + "code VARCHAR(64),"
                    + "leader_id BIGINT,"
                    + "sort_no INT DEFAULT 0,"
                    + "status VARCHAR(16) DEFAULT 'ACTIVE',"
                    + "wecom_dept_id BIGINT,"
                    + "source VARCHAR(16) DEFAULT 'LOCAL',"
                    + "created_at DATETIME,"
                    + "updated_at DATETIME)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS sys_org_sync_config ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "auto_create_department TINYINT DEFAULT 1,"
                    + "auto_create_staff TINYINT DEFAULT 0,"
                    + "default_role VARCHAR(24) DEFAULT 'SALES',"
                    + "default_status VARCHAR(16) DEFAULT 'ACTIVE',"
                    + "default_campus_id BIGINT,"
                    + "auto_assign_campus TINYINT DEFAULT 1,"
                    + "auto_disable_on_leave TINYINT DEFAULT 1,"
                    + "created_at DATETIME,"
                    + "updated_at DATETIME,"
                    + "CONSTRAINT uk_org_sync_config_org UNIQUE (org_id))");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS sys_org_sync_log ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "sync_type VARCHAR(16) DEFAULT 'MANUAL',"
                    + "operator_id BIGINT,"
                    + "dept_created INT DEFAULT 0,"
                    + "dept_updated INT DEFAULT 0,"
                    + "staff_created INT DEFAULT 0,"
                    + "staff_updated INT DEFAULT 0,"
                    + "staff_disabled INT DEFAULT 0,"
                    + "conflict_count INT DEFAULT 0,"
                    + "summary VARCHAR(500),"
                    + "created_at DATETIME)");
            try {
                jdbcTemplate.execute("ALTER TABLE sys_user ADD COLUMN department_id BIGINT");
            } catch (Exception ignored) {
                // 列已存在
            }
            try {
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_sys_department_org ON sys_department (org_id, parent_id)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_sys_department_wecom ON sys_department (org_id, wecom_dept_id)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_org_sync_log_org ON sys_org_sync_log (org_id, id)");
            } catch (Exception ignored) {
                // 索引失败不影响建表
            }
            log.info("org sync schema ready");
        } catch (Exception e) {
            log.warn("org sync schema create failed: {}", e.getMessage());
        }
    }
}
