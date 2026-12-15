package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.util.List;

/**
 * 家校与经营增量结构：课堂相册、满意度调查、家长会记录、微信模板消息、操作审计，
 * 以及班级满班人数、渠道投放成本、家长服务号 openid 三个新字段。
 */
@Slf4j
@Component
@Order(20)
@RequiredArgsConstructor
public class GrowthSchemaMigration implements ApplicationRunner {

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;

    private record Column(String table, String ddl) {
    }

    @Override
    public void run(ApplicationArguments args) {
        createTables();
        List<Column> columns = List.of(
                new Column("edu_student", "ALTER TABLE edu_student ADD COLUMN wechat_openid VARCHAR(128)"),
                new Column("edu_class", "ALTER TABLE edu_class ADD COLUMN capacity INT DEFAULT 12"),
                new Column("mkt_channel", "ALTER TABLE mkt_channel ADD COLUMN cost DECIMAL(12,2) DEFAULT 0")
        );
        for (Column column : columns) {
            try {
                jdbcTemplate.execute(column.ddl());
                log.info("growth schema: {} applied", column.ddl());
            } catch (Exception e) {
                log.debug("growth schema skip {}: {}", column.ddl(), e.getMessage());
            }
        }
        log.info("growth schema ready");
    }

    private void createTables() {
        createQuietly("CREATE TABLE IF NOT EXISTS edu_album_item ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "campus_id BIGINT,"
                + "class_id BIGINT,"
                + "lesson_id BIGINT,"
                + "student_id BIGINT,"
                + "type VARCHAR(16) DEFAULT 'PHOTO',"
                + "url VARCHAR(500) NOT NULL,"
                + "title VARCHAR(120),"
                + "share_token VARCHAR(64),"
                + "created_by BIGINT,"
                + "created_at DATETIME)");
        createQuietly("CREATE TABLE IF NOT EXISTS edu_survey ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "campus_id BIGINT,"
                + "student_id BIGINT,"
                + "teacher_id BIGINT,"
                + "title VARCHAR(120),"
                + "token VARCHAR(64) NOT NULL,"
                + "score INT,"
                + "comment VARCHAR(1000),"
                + "status VARCHAR(16) DEFAULT 'PENDING',"
                + "submitted_at DATETIME,"
                + "created_by BIGINT,"
                + "created_at DATETIME)");
        createQuietly("CREATE TABLE IF NOT EXISTS edu_parent_meeting ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "campus_id BIGINT,"
                + "student_id BIGINT,"
                + "class_id BIGINT,"
                + "meeting_date DATE,"
                + "topic VARCHAR(160),"
                + "content TEXT,"
                + "action_items TEXT,"
                + "teacher_id BIGINT,"
                + "created_by BIGINT,"
                + "created_at DATETIME)");
        createQuietly("CREATE TABLE IF NOT EXISTS sys_wechat_mp_config ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "app_id VARCHAR(64),"
                + "app_secret VARCHAR(128),"
                + "enabled TINYINT DEFAULT 0,"
                + "lesson_template_id VARCHAR(64),"
                + "feedback_template_id VARCHAR(64),"
                + "survey_template_id VARCHAR(64),"
                + "test_openid VARCHAR(128),"
                + "updated_at DATETIME)");
        createQuietly("CREATE TABLE IF NOT EXISTS sys_wechat_mp_log ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "student_id BIGINT,"
                + "openid VARCHAR(128),"
                + "template_id VARCHAR(64),"
                + "title VARCHAR(160),"
                + "content VARCHAR(500),"
                + "status VARCHAR(16) DEFAULT 'SENT',"
                + "error VARCHAR(500),"
                + "created_by BIGINT,"
                + "created_at DATETIME)");
        createQuietly("CREATE TABLE IF NOT EXISTS sys_operation_log ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT,"
                + "user_id BIGINT,"
                + "user_name VARCHAR(64),"
                + "role VARCHAR(32),"
                + "method VARCHAR(8),"
                + "path VARCHAR(255),"
                + "action VARCHAR(120),"
                + "detail VARCHAR(500),"
                + "ip VARCHAR(64),"
                + "status INT,"
                + "duration_ms BIGINT,"
                + "created_at DATETIME)");
    }

    private void createQuietly(String ddl) {
        try {
            jdbcTemplate.execute(ddl);
        } catch (Exception e) {
            log.warn("growth schema create failed: {}", e.getMessage());
        }
    }

    @SuppressWarnings("unused")
    private boolean existsColumn(String table, String column) {
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();
            try (ResultSet rs = meta.getColumns(connection.getCatalog(), null, "%", "%")) {
                while (rs.next()) {
                    String t = rs.getString("TABLE_NAME");
                    String c = rs.getString("COLUMN_NAME");
                    if (t != null && c != null && t.equalsIgnoreCase(table) && c.equalsIgnoreCase(column)) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }
}
