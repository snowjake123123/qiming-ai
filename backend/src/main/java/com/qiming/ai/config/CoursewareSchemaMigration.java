package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 课件在线化：课件 / 版本 / 授权 / 审核 / 访问日志
 */
@Slf4j
@Component
@Order(31)
@RequiredArgsConstructor
public class CoursewareSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS courseware ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "title VARCHAR(160) NOT NULL,"
                    + "subject VARCHAR(40),"
                    + "stage VARCHAR(40),"
                    + "description VARCHAR(1000),"
                    + "visibility VARCHAR(20) DEFAULT 'ORG',"
                    + "status VARCHAR(20) DEFAULT 'ACTIVE',"
                    + "latest_base_version_id BIGINT,"
                    + "page_count INT DEFAULT 0,"
                    + "source_courseware_id BIGINT,"
                    + "created_by BIGINT,"
                    + "created_at DATETIME,"
                    + "updated_at DATETIME)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS courseware_version ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "courseware_id BIGINT NOT NULL,"
                    + "version_no INT NOT NULL,"
                    + "parent_version_id BIGINT,"
                    + "owner_type VARCHAR(20),"
                    + "owner_id BIGINT,"
                    + "status VARCHAR(20),"
                    + "content_json TEXT,"
                    + "meta_json TEXT,"
                    + "dir_ref VARCHAR(240),"
                    + "source_name VARCHAR(200),"
                    + "note VARCHAR(500),"
                    + "page_count INT DEFAULT 0,"
                    + "created_by BIGINT,"
                    + "created_at DATETIME,"
                    + "updated_at DATETIME,"
                    + "submitted_at DATETIME,"
                    + "reviewed_at DATETIME)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS courseware_grant ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "courseware_id BIGINT NOT NULL,"
                    + "target_type VARCHAR(20),"
                    + "target_id BIGINT,"
                    + "can_teach INT DEFAULT 1,"
                    + "can_edit INT DEFAULT 0,"
                    + "expire_at DATETIME,"
                    + "created_by BIGINT,"
                    + "created_at DATETIME)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS courseware_review ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "courseware_id BIGINT,"
                    + "version_id BIGINT,"
                    + "reviewer_id BIGINT,"
                    + "result VARCHAR(20),"
                    + "comment VARCHAR(500),"
                    + "created_at DATETIME)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS courseware_access_log ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "courseware_id BIGINT,"
                    + "version_id BIGINT,"
                    + "user_id BIGINT,"
                    + "page_no INT DEFAULT 1,"
                    + "duration INT DEFAULT 0,"
                    + "ip VARCHAR(60),"
                    + "device VARCHAR(200),"
                    + "created_at DATETIME)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS courseware_annotation ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "courseware_id BIGINT,"
                    + "version_id BIGINT NOT NULL,"
                    + "user_id BIGINT NOT NULL,"
                    + "pages_json TEXT,"
                    + "updated_at DATETIME)");
            try {
                jdbcTemplate.execute("ALTER TABLE courseware_version ADD COLUMN IF NOT EXISTS meta_json TEXT");
            } catch (Exception ignored) {
                // 旧库已有该列
            }
            try {
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_cw_org ON courseware (org_id, status)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_cwv_courseware ON courseware_version (courseware_id, owner_type, owner_id)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_cwv_status ON courseware_version (status)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_cwg_courseware ON courseware_grant (courseware_id)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_cwl_courseware ON courseware_access_log (org_id, courseware_id, created_at)");
                jdbcTemplate.execute("CREATE UNIQUE INDEX IF NOT EXISTS idx_cwa_version_user ON courseware_annotation (version_id, user_id)");
            } catch (Exception ignored) {
                // 索引已存在
            }
            log.info("courseware schema ready");
        } catch (Exception e) {
            log.warn("courseware schema create failed: {}", e.getMessage());
        }
    }
}
