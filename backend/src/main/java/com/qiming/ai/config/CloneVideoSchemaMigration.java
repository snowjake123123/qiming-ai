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

/**
 * 内容工厂 · 克隆人视频：任务表与内容队列的视频字段
 */
@Slf4j
@Component
@Order(76)
@RequiredArgsConstructor
public class CloneVideoSchemaMigration implements ApplicationRunner {

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        createQuietly("CREATE TABLE IF NOT EXISTS mkt_clone_video ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "campus_id BIGINT,"
                + "user_id BIGINT,"
                + "title VARCHAR(128) NOT NULL,"
                + "template_code VARCHAR(32) NOT NULL,"
                + "template_name VARCHAR(64),"
                + "script TEXT,"
                + "presenter_name VARCHAR(64),"
                + "voice_code VARCHAR(32),"
                + "voice_name VARCHAR(32),"
                + "photo_score INT,"
                + "photo_level VARCHAR(8),"
                + "estimated_seconds INT DEFAULT 0,"
                + "estimated_credits INT DEFAULT 0,"
                + "actual_credits INT DEFAULT 0,"
                + "photo_url VARCHAR(300) NOT NULL,"
                + "audio_url VARCHAR(300),"
                + "video_url VARCHAR(300),"
                + "cover_url VARCHAR(300),"
                + "duration_seconds INT DEFAULT 0,"
                + "engine VARCHAR(16) DEFAULT 'local',"
                + "provider_task_id VARCHAR(128),"
                + "status VARCHAR(16) DEFAULT 'PENDING',"
                + "error_msg VARCHAR(500),"
                + "created_at DATETIME,"
                + "finished_at DATETIME)");
        addColumnIfMissing("mkt_clone_video", "engine", "ALTER TABLE mkt_clone_video ADD COLUMN engine VARCHAR(16) DEFAULT 'local'");
        addColumnIfMissing("mkt_clone_video", "provider_task_id", "ALTER TABLE mkt_clone_video ADD COLUMN provider_task_id VARCHAR(128)");
        addColumnIfMissing("mkt_clone_video", "voice_code", "ALTER TABLE mkt_clone_video ADD COLUMN voice_code VARCHAR(32)");
        addColumnIfMissing("mkt_clone_video", "voice_name", "ALTER TABLE mkt_clone_video ADD COLUMN voice_name VARCHAR(32)");
        addColumnIfMissing("mkt_clone_video", "photo_score", "ALTER TABLE mkt_clone_video ADD COLUMN photo_score INT");
        addColumnIfMissing("mkt_clone_video", "photo_level", "ALTER TABLE mkt_clone_video ADD COLUMN photo_level VARCHAR(8)");
        addColumnIfMissing("mkt_clone_video", "estimated_seconds", "ALTER TABLE mkt_clone_video ADD COLUMN estimated_seconds INT DEFAULT 0");
        addColumnIfMissing("mkt_clone_video", "estimated_credits", "ALTER TABLE mkt_clone_video ADD COLUMN estimated_credits INT DEFAULT 0");
        addColumnIfMissing("mkt_clone_video", "actual_credits", "ALTER TABLE mkt_clone_video ADD COLUMN actual_credits INT DEFAULT 0");
        addColumnIfMissing("mkt_content", "video_url", "ALTER TABLE mkt_content ADD COLUMN video_url VARCHAR(300)");
        addColumnIfMissing("mkt_content", "cover_url", "ALTER TABLE mkt_content ADD COLUMN cover_url VARCHAR(300)");
        log.info("clone video schema ready");
    }

    private void addColumnIfMissing(String table, String column, String ddl) {
        if (!existsTable(table) || existsColumn(table, column)) {
            return;
        }
        try {
            jdbcTemplate.execute(ddl);
            log.info("clone video schema: {}.{} added", table, column);
        } catch (Exception e) {
            log.debug("clone video schema skip {}.{}: {}", table, column, e.getMessage());
        }
    }

    private void createQuietly(String ddl) {
        try {
            jdbcTemplate.execute(ddl);
        } catch (Exception e) {
            log.warn("clone video schema create failed: {}", e.getMessage());
        }
    }

    private boolean existsTable(String table) {
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();
            try (ResultSet rs = meta.getTables(connection.getCatalog(), null, "%", new String[]{"TABLE"})) {
                while (rs.next()) {
                    if (table.equalsIgnoreCase(rs.getString("TABLE_NAME"))) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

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
