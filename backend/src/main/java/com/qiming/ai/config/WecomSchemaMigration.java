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
import java.util.ArrayList;
import java.util.List;

/**
 * 企微多客服 + AI 自动回复的增量结构迁移（H2 / MySQL 通用，幂等）
 */
@Slf4j
@Component
@Order(1)
@RequiredArgsConstructor
public class WecomSchemaMigration implements ApplicationRunner {

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;

    private record Column(String table, String name, String ddl) {
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        createTables();
        List<Column> columns = List.of(
                new Column("wecom_config", "auto_reply", "ALTER TABLE wecom_config ADD COLUMN auto_reply TINYINT DEFAULT 1"),
                new Column("wecom_config", "auto_reply_prompt", "ALTER TABLE wecom_config ADD COLUMN auto_reply_prompt VARCHAR(1000)"),
                new Column("wecom_config", "auto_reply_max", "ALTER TABLE wecom_config ADD COLUMN auto_reply_max INT DEFAULT 15"),
                new Column("wecom_config", "human_delay", "ALTER TABLE wecom_config ADD COLUMN human_delay TINYINT DEFAULT 1"),
                new Column("wecom_config", "ai_suggest", "ALTER TABLE wecom_config ADD COLUMN ai_suggest TINYINT DEFAULT 1"),
                new Column("wecom_config", "welcome_message", "ALTER TABLE wecom_config ADD COLUMN welcome_message VARCHAR(500)"),
                new Column("wecom_config", "app_secret", "ALTER TABLE wecom_config ADD COLUMN app_secret VARCHAR(160)"),
                new Column("wecom_config", "callback_url", "ALTER TABLE wecom_config ADD COLUMN callback_url VARCHAR(300)"),
                new Column("wecom_config", "mode", "ALTER TABLE wecom_config ADD COLUMN mode VARCHAR(16) DEFAULT 'WECOM'"),
                new Column("wecom_config", "standalone_secret", "ALTER TABLE wecom_config ADD COLUMN standalone_secret VARCHAR(160)"),
                new Column("wecom_config", "handoff_strategy", "ALTER TABLE wecom_config ADD COLUMN handoff_strategy VARCHAR(24) DEFAULT 'LEAST_ACTIVE'"),
                new Column("wecom_config", "handoff_last_agent_id", "ALTER TABLE wecom_config ADD COLUMN handoff_last_agent_id BIGINT"),
                new Column("wecom_config", "handoff_prompt", "ALTER TABLE wecom_config ADD COLUMN handoff_prompt TINYINT DEFAULT 1"),
                new Column("wecom_config", "card_on_handoff", "ALTER TABLE wecom_config ADD COLUMN card_on_handoff TINYINT DEFAULT 0"),
                new Column("wecom_config", "card_guide_text", "ALTER TABLE wecom_config ADD COLUMN card_guide_text VARCHAR(500)"),
                new Column("wecom_config", "card_qr_fallback", "ALTER TABLE wecom_config ADD COLUMN card_qr_fallback TINYINT DEFAULT 1"),
                new Column("wecom_conversation", "last_business_card_at", "ALTER TABLE wecom_conversation ADD COLUMN last_business_card_at DATETIME"),
                new Column("wecom_conversation", "handoff_servicer_userid", "ALTER TABLE wecom_conversation ADD COLUMN handoff_servicer_userid VARCHAR(64)"),
                new Column("wecom_message", "sender_name", "ALTER TABLE wecom_message ADD COLUMN sender_name VARCHAR(64)"),
                new Column("sys_user", "wecom_userid", "ALTER TABLE sys_user ADD COLUMN wecom_userid VARCHAR(64)"),
                new Column("sys_user", "wecom_qr_url", "ALTER TABLE sys_user ADD COLUMN wecom_qr_url VARCHAR(500)"),
                new Column("wecom_conversation", "handoff_status", "ALTER TABLE wecom_conversation ADD COLUMN handoff_status VARCHAR(16) DEFAULT 'AI'"),
                new Column("wecom_conversation", "assigned_agent_id", "ALTER TABLE wecom_conversation ADD COLUMN assigned_agent_id BIGINT"),
                new Column("wecom_conversation", "handoff_at", "ALTER TABLE wecom_conversation ADD COLUMN handoff_at DATETIME"),
                new Column("wecom_conversation", "claimed_at", "ALTER TABLE wecom_conversation ADD COLUMN claimed_at DATETIME"),
                new Column("wecom_conversation", "handoff_note", "ALTER TABLE wecom_conversation ADD COLUMN handoff_note VARCHAR(500)"),
                new Column("wecom_conversation", "closed_at", "ALTER TABLE wecom_conversation ADD COLUMN closed_at DATETIME"),
                new Column("sys_org", "code", "ALTER TABLE sys_org ADD COLUMN code VARCHAR(32)"),
                new Column("sys_org", "contact_name", "ALTER TABLE sys_org ADD COLUMN contact_name VARCHAR(32)"),
                new Column("sys_org", "contact_phone", "ALTER TABLE sys_org ADD COLUMN contact_phone VARCHAR(32)"),
                new Column("sys_org", "status", "ALTER TABLE sys_org ADD COLUMN status VARCHAR(16) DEFAULT 'ACTIVE'"),
                new Column("sys_user", "status", "ALTER TABLE sys_user ADD COLUMN status VARCHAR(16) DEFAULT 'ACTIVE'"),
                new Column("sys_user", "last_login_at", "ALTER TABLE sys_user ADD COLUMN last_login_at DATETIME"),
                new Column("edu_checkin", "teacher_score", "ALTER TABLE edu_checkin ADD COLUMN teacher_score INT"),
                new Column("edu_checkin", "score_estimated", "ALTER TABLE edu_checkin ADD COLUMN score_estimated TINYINT DEFAULT 0"),
                new Column("wecom_conversation", "open_kf_id", "ALTER TABLE wecom_conversation ADD COLUMN open_kf_id VARCHAR(64)"),
                new Column("wecom_message", "open_kf_id", "ALTER TABLE wecom_message ADD COLUMN open_kf_id VARCHAR(64)"),
                new Column("wecom_message", "auto_reply", "ALTER TABLE wecom_message ADD COLUMN auto_reply TINYINT DEFAULT 0"),
                new Column("wecom_message", "auto_turn", "ALTER TABLE wecom_message ADD COLUMN auto_turn TINYINT DEFAULT 0"),
                new Column("wecom_message", "send_status", "ALTER TABLE wecom_message ADD COLUMN send_status VARCHAR(16) DEFAULT 'SENT'"),
                new Column("wecom_message", "fail_type", "ALTER TABLE wecom_message ADD COLUMN fail_type INT"),
                new Column("wecom_message", "media_path", "ALTER TABLE wecom_message ADD COLUMN media_path VARCHAR(500)"),
                new Column("wecom_message", "media_id", "ALTER TABLE wecom_message ADD COLUMN media_id VARCHAR(200)"),
                new Column("wecom_message", "file_name", "ALTER TABLE wecom_message ADD COLUMN file_name VARCHAR(200)"),
                new Column("edu_checkin", "share_token", "ALTER TABLE edu_checkin ADD COLUMN share_token VARCHAR(40)"),
                new Column("edu_feedback", "share_token", "ALTER TABLE edu_feedback ADD COLUMN share_token VARCHAR(40)"),
                new Column("mkt_content", "publish_url", "ALTER TABLE mkt_content ADD COLUMN publish_url VARCHAR(300)"),
                new Column("crm_renewal", "done_lessons", "ALTER TABLE crm_renewal ADD COLUMN done_lessons INT DEFAULT 0"),
                new Column("crm_lead", "student_id", "ALTER TABLE crm_lead ADD COLUMN student_id BIGINT"),
                new Column("sys_user", "student_id", "ALTER TABLE sys_user ADD COLUMN student_id BIGINT"),
                new Column("edu_class", "course_id", "ALTER TABLE edu_class ADD COLUMN course_id BIGINT"),
                new Column("edu_lesson", "course_id", "ALTER TABLE edu_lesson ADD COLUMN course_id BIGINT"),
                new Column("edu_lesson_plan", "course_id", "ALTER TABLE edu_lesson_plan ADD COLUMN course_id BIGINT"),
                new Column("edu_lesson_plan", "course_name", "ALTER TABLE edu_lesson_plan ADD COLUMN course_name VARCHAR(64)"),
                new Column("edu_checkin", "mode", "ALTER TABLE edu_checkin ADD COLUMN mode VARCHAR(16)"),
                new Column("edu_checkin", "quiz_id", "ALTER TABLE edu_checkin ADD COLUMN quiz_id BIGINT"),
                new Column("edu_checkin", "quiz_title", "ALTER TABLE edu_checkin ADD COLUMN quiz_title VARCHAR(80)"),
                new Column("edu_checkin", "quiz_json", "ALTER TABLE edu_checkin ADD COLUMN quiz_json TEXT"),
                new Column("edu_checkin", "answers_json", "ALTER TABLE edu_checkin ADD COLUMN answers_json TEXT"),
                new Column("edu_quiz", "status", "ALTER TABLE edu_quiz ADD COLUMN status VARCHAR(16) DEFAULT 'PUBLISHED'"),
                new Column("edu_quiz", "published_at", "ALTER TABLE edu_quiz ADD COLUMN published_at DATETIME"),
                new Column("edu_quiz", "created_by", "ALTER TABLE edu_quiz ADD COLUMN created_by BIGINT"),
                new Column("edu_quiz", "unit_name", "ALTER TABLE edu_quiz ADD COLUMN unit_name VARCHAR(80)"),
                new Column("wecom_kf", "ai_enabled", "ALTER TABLE wecom_kf ADD COLUMN ai_enabled TINYINT DEFAULT 1"),
                new Column("wecom_kf", "ai_prompt", "ALTER TABLE wecom_kf ADD COLUMN ai_prompt VARCHAR(2000)"),
                new Column("wecom_kf", "ai_max", "ALTER TABLE wecom_kf ADD COLUMN ai_max INT"),
                new Column("wecom_kf", "ai_scope", "ALTER TABLE wecom_kf ADD COLUMN ai_scope VARCHAR(200) DEFAULT 'ORG,COURSE'"),
                new Column("wecom_kf", "handoff_agent_id", "ALTER TABLE wecom_kf ADD COLUMN handoff_agent_id BIGINT")
        );
        boolean standaloneSecretExisted = existsColumn("wecom_config", "standalone_secret");
        int applied = 0;
        for (Column column : columns) {
            if (!exists(column.table()) || existsColumn(column.table(), column.name())) {
                continue;
            }
            try {
                jdbcTemplate.execute(column.ddl());
                applied++;
                log.info("schema migration: {}.{} added", column.table(), column.name());
            } catch (Exception e) {
                log.warn("schema migration failed for {}.{}: {}", column.table(), column.name(), e.getMessage());
            }
        }
        if (applied == 0) {
            log.info("wecom schema up to date");
        }
        // 首次新增独立版 Secret 字段时，把当前独立版配置原本存在 secret 字段的密钥迁移过去（兼容旧数据）
        if (!standaloneSecretExisted) {
            try {
                int migrated = jdbcTemplate.update("UPDATE wecom_config SET standalone_secret = secret "
                        + "WHERE mode = 'STANDALONE' AND standalone_secret IS NULL AND secret IS NOT NULL AND secret <> ''");
                if (migrated > 0) {
                    log.info("schema migration: standalone_secret backfilled rows={}", migrated);
                }
            } catch (Exception e) {
                log.warn("schema migration: standalone_secret backfill failed: {}", e.getMessage());
            }
        }
        rebuildConversationUniqueKey();
    }

    /**
     * 新表：校区课程库（H2 / MySQL 通用）
     */
    private void createTables() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS edu_course ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "name VARCHAR(64) NOT NULL,"
                    + "category VARCHAR(32),"
                    + "level VARCHAR(32),"
                    + "age_range VARCHAR(32),"
                    + "total_lessons INT DEFAULT 0,"
                    + "description VARCHAR(500),"
                    + "status VARCHAR(16) DEFAULT 'ACTIVE',"
                    + "created_at DATETIME,"
                    + "updated_at DATETIME)");
        } catch (Exception e) {
            log.warn("schema migration: edu_course create failed: {}", e.getMessage());
        }
        createQuietly("CREATE TABLE IF NOT EXISTS edu_material ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "course_id BIGINT NOT NULL,"
                + "name VARCHAR(120) NOT NULL,"
                + "type VARCHAR(16) NOT NULL,"
                + "file_url VARCHAR(400),"
                + "ocr_text TEXT,"
                + "analysis_json TEXT,"
                + "status VARCHAR(16) DEFAULT 'ANALYZING',"
                + "created_at DATETIME,"
                + "updated_at DATETIME)");
        createQuietly("CREATE TABLE IF NOT EXISTS edu_content_pack ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "course_id BIGINT NOT NULL,"
                + "material_id BIGINT,"
                + "unit_name VARCHAR(80),"
                + "title VARCHAR(120) NOT NULL,"
                + "intro VARCHAR(500),"
                + "blocks_json TEXT,"
                + "status VARCHAR(16) DEFAULT 'DRAFT',"
                + "published_at DATETIME,"
                + "created_at DATETIME,"
                + "updated_at DATETIME)");
        createQuietly("CREATE TABLE IF NOT EXISTS edu_quiz ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "course_id BIGINT NOT NULL,"
                + "material_id BIGINT,"
                + "type VARCHAR(16) NOT NULL,"
                + "title VARCHAR(120),"
                + "questions_json TEXT,"
                + "created_at DATETIME)");
    }

    private void createQuietly(String ddl) {
        try {
            jdbcTemplate.execute(ddl);
        } catch (Exception e) {
            log.warn("schema migration create failed: {}", e.getMessage());
        }
    }

    /**
     * 会话唯一维度从「客户」改为「客户 + 客服」，避免同一客户给多个客服发消息时被合并
     */
    private void rebuildConversationUniqueKey() {
        if (!exists("wecom_conversation") || existsUniqueOnKf()) {
            return;
        }
        for (String ddl : new String[]{
                "ALTER TABLE wecom_conversation DROP CONSTRAINT IF EXISTS uk_conv_user",
                "DROP INDEX IF EXISTS uk_conv_user",
                "ALTER TABLE wecom_conversation DROP INDEX uk_conv_user"
        }) {
            try {
                jdbcTemplate.execute(ddl);
            } catch (Exception ignored) {
                // H2 与 MySQL 语法不同，逐个尝试
            }
        }
        for (String ddl : new String[]{
                "ALTER TABLE wecom_conversation ADD CONSTRAINT uk_conv_kf UNIQUE (org_id, open_kf_id, external_user_id)",
                "CREATE UNIQUE INDEX uk_conv_kf ON wecom_conversation (org_id, open_kf_id, external_user_id)"
        }) {
            try {
                jdbcTemplate.execute(ddl);
                log.info("wecom conversation unique key rebuilt on (org_id, open_kf_id, external_user_id)");
                return;
            } catch (Exception e) {
                log.warn("rebuild conversation unique key attempt failed: {}", e.getMessage());
            }
        }
    }

    private boolean existsUniqueOnKf() {
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();
            try (ResultSet rs = meta.getIndexInfo(connection.getCatalog(), null, "%", true, false)) {
                while (rs.next()) {
                    String table = rs.getString("TABLE_NAME");
                    String column = rs.getString("COLUMN_NAME");
                    if (table != null && column != null
                            && table.equalsIgnoreCase("wecom_conversation")
                            && column.equalsIgnoreCase("open_kf_id")) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean exists(String table) {
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();
            List<String> names = new ArrayList<>();
            try (ResultSet rs = meta.getTables(connection.getCatalog(), null, "%", new String[]{"TABLE"})) {
                while (rs.next()) {
                    names.add(rs.getString("TABLE_NAME").toLowerCase());
                }
            }
            return names.contains(table.toLowerCase());
        } catch (Exception e) {
            return true;
        }
    }

    private boolean existsColumn(String table, String column) {
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();
            try (ResultSet rs = meta.getColumns(connection.getCatalog(), null, "%", "%")) {
                while (rs.next()) {
                    String t = rs.getString("TABLE_NAME");
                    String c = rs.getString("COLUMN_NAME");
                    if (t != null && c != null
                            && t.equalsIgnoreCase(table) && c.equalsIgnoreCase(column)) {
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
