package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 企微 AI 助理：机器人配置、配对码、会话上下文、消息审计、确认卡动作、审计与推送幂等（H2 / MySQL 通用，幂等）
 */
@Slf4j
@Component
@Order(91)
@RequiredArgsConstructor
public class WecomAiBotSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS wecom_ai_bot_config ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "enabled TINYINT DEFAULT 0,"
                    + "bot_id VARCHAR(128),"
                    + "bot_secret_enc VARCHAR(512),"
                    + "bot_name VARCHAR(64),"
                    + "welcome_message VARCHAR(1000),"
                    + "system_prompt VARCHAR(2000),"
                    + "default_campus_id BIGINT,"
                    + "allowed_roles_json VARCHAR(500),"
                    + "tool_permissions_json TEXT,"
                    + "group_policy_json TEXT,"
                    + "push_config_json TEXT,"
                    + "sop_json TEXT,"
                    + "daily_write_limit INT DEFAULT 30,"
                    + "confirm_expire_minutes INT DEFAULT 10,"
                    + "status VARCHAR(24) DEFAULT 'DISCONNECTED',"
                    + "last_connected_at DATETIME,"
                    + "last_heartbeat_at DATETIME,"
                    + "last_error VARCHAR(300),"
                    + "gateway_version VARCHAR(64),"
                    + "version INT DEFAULT 1,"
                    + "created_by BIGINT,"
                    + "created_at DATETIME,"
                    + "updated_at DATETIME,"
                    + "CONSTRAINT uk_wecom_ai_bot_org UNIQUE (org_id))");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS wecom_ai_bot_bind_code ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "user_id BIGINT NOT NULL,"
                    + "code VARCHAR(8) NOT NULL,"
                    + "expires_at DATETIME,"
                    + "used_at DATETIME,"
                    + "attempts INT DEFAULT 0,"
                    + "created_by BIGINT,"
                    + "created_at DATETIME)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS wecom_ai_bot_conversation ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "user_id BIGINT,"
                    + "wecom_userid VARCHAR(80) NOT NULL,"
                    + "chat_id VARCHAR(128) NOT NULL DEFAULT '',"
                    + "chat_type VARCHAR(16) DEFAULT 'single',"
                    + "context_json TEXT,"
                    + "summary VARCHAR(1000),"
                    + "message_count INT DEFAULT 0,"
                    + "last_message_at DATETIME,"
                    + "created_at DATETIME,"
                    + "updated_at DATETIME,"
                    + "CONSTRAINT uk_wecom_ai_bot_conv UNIQUE (org_id, wecom_userid, chat_type, chat_id))");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS wecom_ai_bot_message ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "conversation_id BIGINT,"
                    + "user_id BIGINT,"
                    + "wecom_userid VARCHAR(80),"
                    + "chat_id VARCHAR(128),"
                    + "chat_type VARCHAR(16),"
                    + "msg_id VARCHAR(128),"
                    + "direction VARCHAR(8),"
                    + "msg_type VARCHAR(16),"
                    + "content TEXT,"
                    + "tool_calls_json TEXT,"
                    + "ai_source VARCHAR(16),"
                    + "prompt_tokens INT DEFAULT 0,"
                    + "completion_tokens INT DEFAULT 0,"
                    + "credits DECIMAL(10,2) DEFAULT 0,"
                    + "latency_ms INT DEFAULT 0,"
                    + "status VARCHAR(16),"
                    + "error VARCHAR(300),"
                    + "feedback VARCHAR(16),"
                    + "created_at DATETIME,"
                    + "CONSTRAINT uk_wecom_ai_bot_msg UNIQUE (org_id, msg_id))");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS wecom_ai_bot_action ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "user_id BIGINT,"
                    + "wecom_userid VARCHAR(80),"
                    + "conversation_id BIGINT,"
                    + "action_key VARCHAR(64) NOT NULL,"
                    + "tool_name VARCHAR(64),"
                    + "payload_json TEXT,"
                    + "preview_text VARCHAR(1000),"
                    + "status VARCHAR(16) DEFAULT 'PENDING',"
                    + "result_json TEXT,"
                    + "error VARCHAR(300),"
                    + "expires_at DATETIME,"
                    + "executed_at DATETIME,"
                    + "created_at DATETIME,"
                    + "updated_at DATETIME,"
                    + "CONSTRAINT uk_wecom_ai_bot_action UNIQUE (action_key))");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS wecom_ai_bot_audit ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "user_id BIGINT,"
                    + "actor_name VARCHAR(80),"
                    + "action VARCHAR(64),"
                    + "target_type VARCHAR(32),"
                    + "target_id VARCHAR(64),"
                    + "detail_json TEXT,"
                    + "ip VARCHAR(64),"
                    + "created_at DATETIME)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS wecom_ai_bot_push_log ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "user_id BIGINT,"
                    + "push_type VARCHAR(32),"
                    + "push_date VARCHAR(16),"
                    + "status VARCHAR(16),"
                    + "error VARCHAR(300),"
                    + "created_at DATETIME,"
                    + "CONSTRAINT uk_wecom_ai_bot_push UNIQUE (org_id, user_id, push_type, push_date))");
            try {
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_wecom_ai_bot_msg_org ON wecom_ai_bot_message (org_id, created_at)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_wecom_ai_bot_msg_user ON wecom_ai_bot_message (org_id, user_id, created_at)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_wecom_ai_bot_bind_org ON wecom_ai_bot_bind_code (org_id, code)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_wecom_ai_bot_action_org ON wecom_ai_bot_action (org_id, status)");
            } catch (Exception ignored) {
                // 索引失败不影响建表
            }
            log.info("wecom ai bot schema ready");
        } catch (Exception e) {
            log.warn("wecom ai bot schema create failed: {}", e.getMessage());
        }
    }
}
