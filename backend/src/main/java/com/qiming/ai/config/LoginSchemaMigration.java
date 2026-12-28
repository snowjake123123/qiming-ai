package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 企业微信 / 微信登录：OAuth 绑定关系、一次性 state、一次性登录票据、家长绑定邀请、登录日志、令牌版本。
 */
@Slf4j
@Component
@Order(92)
@RequiredArgsConstructor
public class LoginSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            alterQuietly("ALTER TABLE sys_user ADD COLUMN token_version INT DEFAULT 0");
            alterQuietly("ALTER TABLE sys_oauth_binding ADD COLUMN union_id VARCHAR(64) DEFAULT ''");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS sys_oauth_binding ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "user_id BIGINT NOT NULL,"
                    + "provider VARCHAR(16) NOT NULL,"
                    + "open_id VARCHAR(128) NOT NULL,"
                    + "corp_id VARCHAR(64) DEFAULT '',"
                    + "nickname VARCHAR(100) DEFAULT '',"
                    + "avatar VARCHAR(500) DEFAULT '',"
                    + "status VARCHAR(16) DEFAULT 'ACTIVE',"
                    + "bound_at DATETIME,"
                    + "unbound_at DATETIME,"
                    + "created_at DATETIME,"
                    + "updated_at DATETIME,"
                    + "CONSTRAINT uk_oauth_binding UNIQUE (org_id, provider, corp_id, open_id))");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS sys_oauth_state ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "state VARCHAR(64) NOT NULL,"
                    + "org_id BIGINT NOT NULL,"
                    + "provider VARCHAR(16) NOT NULL,"
                    + "scene VARCHAR(32) NOT NULL,"
                    + "user_id BIGINT,"
                    + "invite_token VARCHAR(64) DEFAULT '',"
                    + "redirect_url VARCHAR(500) DEFAULT '',"
                    + "nonce VARCHAR(64) DEFAULT '',"
                    + "expires_at DATETIME,"
                    + "used_at DATETIME,"
                    + "created_at DATETIME,"
                    + "CONSTRAINT uk_oauth_state UNIQUE (state))");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS sys_oauth_login_ticket ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "ticket VARCHAR(64) NOT NULL,"
                    + "org_id BIGINT NOT NULL,"
                    + "user_id BIGINT NOT NULL,"
                    + "provider VARCHAR(16) NOT NULL,"
                    + "expires_at DATETIME,"
                    + "used_at DATETIME,"
                    + "created_at DATETIME,"
                    + "CONSTRAINT uk_oauth_login_ticket UNIQUE (ticket))");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS sys_oauth_bind_invite ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "student_id BIGINT NOT NULL,"
                    + "token VARCHAR(64) NOT NULL,"
                    + "code VARCHAR(8) NOT NULL,"
                    + "created_by BIGINT,"
                    + "expires_at DATETIME,"
                    + "used_at DATETIME,"
                    + "revoked_at DATETIME,"
                    + "created_at DATETIME,"
                    + "CONSTRAINT uk_oauth_bind_invite_token UNIQUE (token))");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS sys_login_log ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT,"
                    + "user_id BIGINT,"
                    + "username VARCHAR(64) DEFAULT '',"
                    + "provider VARCHAR(16) DEFAULT 'PASSWORD',"
                    + "success TINYINT DEFAULT 1,"
                    + "message VARCHAR(300) DEFAULT '',"
                    + "ip VARCHAR(64) DEFAULT '',"
                    + "user_agent VARCHAR(300) DEFAULT '',"
                    + "created_at DATETIME)");
            try {
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_oauth_binding_user ON sys_oauth_binding (org_id, user_id)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_oauth_binding_union ON sys_oauth_binding (org_id, provider, union_id)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_oauth_bind_invite_student ON sys_oauth_bind_invite (org_id, student_id)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_login_log_org ON sys_login_log (org_id, id)");
            } catch (Exception ignored) {
                // 索引失败不影响建表
            }
            log.info("login schema ready");
        } catch (Exception e) {
            log.warn("login schema migration failed: {}", e.getMessage());
        }
    }

    private void alterQuietly(String sql) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception ignored) {
            // 列已存在
        }
    }
}
