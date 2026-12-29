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
            addColumnIfMissing("courseware_version", "revision", "INT DEFAULT 0");
            // MySQL 下 TEXT 只有 64KB，富 scene 可能超过；H2 会忽略不支持的 MODIFY 语法
            try {
                jdbcTemplate.execute("ALTER TABLE courseware_version MODIFY COLUMN content_json MEDIUMTEXT");
                jdbcTemplate.execute("ALTER TABLE courseware_version MODIFY COLUMN meta_json MEDIUMTEXT");
            } catch (Exception ignored) {
                // H2 或无需扩容时忽略
            }
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS courseware_asset ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "courseware_id BIGINT,"
                    + "name VARCHAR(200),"
                    + "type VARCHAR(20),"
                    + "mime VARCHAR(100),"
                    + "size BIGINT DEFAULT 0,"
                    + "storage_path VARCHAR(300),"
                    + "created_by BIGINT,"
                    + "created_at DATETIME)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS courseware_comment ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "courseware_id BIGINT,"
                    + "version_id BIGINT NOT NULL,"
                    + "page_no INT,"
                    + "element_id VARCHAR(80),"
                    + "user_id BIGINT,"
                    + "content VARCHAR(1000),"
                    + "mentions_json VARCHAR(500),"
                    + "parent_id BIGINT,"
                    + "resolved INT DEFAULT 0,"
                    + "resolved_by BIGINT,"
                    + "resolved_at DATETIME,"
                    + "created_at DATETIME)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS courseware_quiz_response ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "courseware_id BIGINT,"
                    + "version_id BIGINT NOT NULL,"
                    + "user_id BIGINT NOT NULL,"
                    + "page_no INT,"
                    + "element_id VARCHAR(80),"
                    + "answer_json VARCHAR(300),"
                    + "correct INT DEFAULT 0,"
                    + "created_at DATETIME,"
                    + "updated_at DATETIME)");
            try {
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_cw_org ON courseware (org_id, status)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_cwv_courseware ON courseware_version (courseware_id, owner_type, owner_id)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_cwv_status ON courseware_version (status)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_cwg_courseware ON courseware_grant (courseware_id)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_cwl_courseware ON courseware_access_log (org_id, courseware_id, created_at)");
                jdbcTemplate.execute("CREATE UNIQUE INDEX IF NOT EXISTS idx_cwa_version_user ON courseware_annotation (version_id, user_id)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_cwasset_org ON courseware_asset (org_id, created_at)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_cwcomment_version ON courseware_comment (version_id, page_no)");
                jdbcTemplate.execute("CREATE UNIQUE INDEX IF NOT EXISTS idx_cwquiz_version_user ON courseware_quiz_response (version_id, page_no, element_id, user_id)");
            } catch (Exception ignored) {
                // 索引已存在
            }
            log.info("courseware schema ready");
        } catch (Exception e) {
            log.warn("courseware schema create failed: {}", e.getMessage());
        }
    }

    /**
     * H2 / MySQL 通用的加列方式：先探测列是否存在，不存在再 ALTER，避免 MySQL 不支持 ADD COLUMN IF NOT EXISTS
     */
    private void addColumnIfMissing(String table, String column, String definition) {
        try {
            jdbcTemplate.queryForObject("SELECT " + column + " FROM " + table + " WHERE 1=0", Object.class);
            return;
        } catch (Exception ignored) {
            // 列不存在，继续补列
        }
        try {
            jdbcTemplate.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
        } catch (Exception ignored) {
            // 并发启动或旧库已存在
        }
    }
}
