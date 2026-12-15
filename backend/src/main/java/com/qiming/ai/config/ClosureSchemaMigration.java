package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 闭环补齐：统一待办表 + 家长消息中心表
 */
@Slf4j
@Component
@Order(24)
@RequiredArgsConstructor
public class ClosureSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS sys_todo ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "campus_id BIGINT,"
                    + "type VARCHAR(40),"
                    + "title VARCHAR(160),"
                    + "content VARCHAR(1000),"
                    + "ref_type VARCHAR(40),"
                    + "ref_id BIGINT,"
                    + "assignee_id BIGINT,"
                    + "due_at DATETIME,"
                    + "status VARCHAR(20),"
                    + "created_at DATETIME,"
                    + "done_at DATETIME,"
                    + "done_by BIGINT)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS msg_notification ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "student_id BIGINT,"
                    + "type VARCHAR(40),"
                    + "title VARCHAR(160),"
                    + "content VARCHAR(1000),"
                    + "ref_type VARCHAR(40),"
                    + "ref_id BIGINT,"
                    + "read_at DATETIME,"
                    + "created_at DATETIME)");
            try {
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_todo_org ON sys_todo (org_id, status, assignee_id)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_notify_student ON msg_notification (org_id, student_id, read_at)");
            } catch (Exception ignored) {
                // 索引已存在
            }
            try {
                jdbcTemplate.execute("ALTER TABLE sys_todo ADD COLUMN overdue_notified INT DEFAULT 0");
            } catch (Exception ignored) {
                // 字段已存在
            }
            try {
                jdbcTemplate.execute("ALTER TABLE edu_trial_invite ADD COLUMN channel_code VARCHAR(40)");
            } catch (Exception ignored) {
                // 字段已存在
            }
            try {
                jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS sys_sms_log ("
                        + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                        + "org_id BIGINT NOT NULL,"
                        + "student_id BIGINT,"
                        + "phone VARCHAR(20),"
                        + "title VARCHAR(160),"
                        + "content VARCHAR(500),"
                        + "provider VARCHAR(20),"
                        + "status VARCHAR(20),"
                        + "error VARCHAR(480),"
                        + "created_at DATETIME)");
            } catch (Exception ignored) {
                // 表已存在
            }
            // 通知通道扩展：客服消息兜底 + 短信触达
            String[] mpColumns = {
                    "mp_type VARCHAR(20)",
                    "kf_fallback INT DEFAULT 0",
                    "sms_enabled INT DEFAULT 0",
                    "sms_provider VARCHAR(20)",
                    "sms_access_key VARCHAR(160)",
                    "sms_access_secret VARCHAR(240)",
                    "sms_sign_name VARCHAR(80)",
                    "sms_template_code VARCHAR(80)",
                    "sms_param_key VARCHAR(40)",
                    "sms_fallback_only INT DEFAULT 1",
                    "test_phone VARCHAR(20)"
            };
            for (String column : mpColumns) {
                try {
                    jdbcTemplate.execute("ALTER TABLE sys_wechat_mp_config ADD COLUMN " + column);
                } catch (Exception ignored) {
                    // 字段已存在
                }
            }
            log.info("closure schema ready");
        } catch (Exception e) {
            log.warn("closure schema create failed: {}", e.getMessage());
        }
    }
}
