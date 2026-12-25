package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 企业微信接入中心：统一主体、能力状态、回调密钥、同步日志、配置审计与快照（H2 / MySQL 通用，幂等）
 */
@Slf4j
@Component
@Order(90)
@RequiredArgsConstructor
public class WecomAccessCenterSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS wecom_access_config ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "corp_id VARCHAR(64),"
                    + "corp_name VARCHAR(120),"
                    + "access_mode VARCHAR(16) DEFAULT 'SELF',"
                    + "mode VARCHAR(16) DEFAULT 'WECOM',"
                    + "status VARCHAR(24) DEFAULT 'ACTIVE',"
                    + "enabled TINYINT DEFAULT 1,"
                    + "version INT DEFAULT 1,"
                    + "last_check_at DATETIME,"
                    + "last_error VARCHAR(500),"
                    + "created_at DATETIME,"
                    + "updated_at DATETIME,"
                    + "CONSTRAINT uk_wecom_access_org UNIQUE (org_id))");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS wecom_capability_state ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "capability VARCHAR(32) NOT NULL,"
                    + "status VARCHAR(24) DEFAULT 'NOT_CONFIGURED',"
                    + "enabled TINYINT DEFAULT 1,"
                    + "secret_mode VARCHAR(16),"
                    + "last_check_at DATETIME,"
                    + "last_sync_at DATETIME,"
                    + "last_error VARCHAR(500),"
                    + "last_message VARCHAR(500),"
                    + "updated_at DATETIME,"
                    + "CONSTRAINT uk_wecom_capability_org UNIQUE (org_id, capability))");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS wecom_callback_state ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "capability VARCHAR(32) NOT NULL,"
                    + "scope VARCHAR(16) DEFAULT 'ORG',"
                    + "token VARCHAR(128),"
                    + "aes_key VARCHAR(255),"
                    + "pending_token VARCHAR(128),"
                    + "pending_aes_key VARCHAR(255),"
                    + "status VARCHAR(24) DEFAULT 'NOT_CONFIGURED',"
                    + "last_event_at DATETIME,"
                    + "last_test_at DATETIME,"
                    + "last_error VARCHAR(500),"
                    + "updated_at DATETIME,"
                    + "CONSTRAINT uk_wecom_callback_org UNIQUE (org_id, capability, scope))");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS wecom_config_audit ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "action VARCHAR(64),"
                    + "detail VARCHAR(1000),"
                    + "reason VARCHAR(300),"
                    + "actor_id BIGINT,"
                    + "actor_name VARCHAR(80),"
                    + "created_at DATETIME)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS wecom_config_snapshot ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "action VARCHAR(64),"
                    + "reason VARCHAR(300),"
                    + "snapshot_json CLOB,"
                    + "actor_id BIGINT,"
                    + "actor_name VARCHAR(80),"
                    + "created_at DATETIME)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS wecom_sync_log ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "sync_type VARCHAR(32),"
                    + "trigger_type VARCHAR(16) DEFAULT 'MANUAL',"
                    + "status VARCHAR(16) DEFAULT 'SUCCESS',"
                    + "success_count INT DEFAULT 0,"
                    + "fail_count INT DEFAULT 0,"
                    + "error_text VARCHAR(1000),"
                    + "actor_id BIGINT,"
                    + "started_at DATETIME,"
                    + "finished_at DATETIME)");
            try {
                jdbcTemplate.execute("ALTER TABLE wecom_customer_contact ADD COLUMN corp_id VARCHAR(64)");
            } catch (Exception ignored) {
                // 列已存在
            }
            try {
                jdbcTemplate.execute("ALTER TABLE wecom_callback_state ADD COLUMN pending_verified TINYINT DEFAULT 0");
            } catch (Exception ignored) {
                // 列已存在
            }
            try {
                jdbcTemplate.execute("ALTER TABLE wecom_group_send_task ADD COLUMN corp_id VARCHAR(64)");
            } catch (Exception ignored) {
                // 列已存在
            }
            try {
                jdbcTemplate.execute("ALTER TABLE sys_user ADD COLUMN wecom_corp_id VARCHAR(64)");
            } catch (Exception ignored) {
                // 列已存在
            }
            try {
                jdbcTemplate.execute("ALTER TABLE sys_org_sync_config ADD COLUMN auto_sync_position TINYINT DEFAULT 0");
            } catch (Exception ignored) {
                // 列已存在
            }
            try {
                jdbcTemplate.execute("ALTER TABLE wecom_capability_state ADD COLUMN last_message VARCHAR(500)");
            } catch (Exception ignored) {
                // 列已存在
            }
            try {
                jdbcTemplate.update("UPDATE wecom_capability_state SET last_message = last_error, last_error = '' "
                        + "WHERE status = 'OK' AND last_error IS NOT NULL AND last_error <> ''");
            } catch (Exception ignored) {
                // 历史成功提示迁移失败不影响启动
            }
            try {
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_wecom_capability_org ON wecom_capability_state (org_id)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_wecom_sync_log_org ON wecom_sync_log (org_id, id)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_wecom_config_audit_org ON wecom_config_audit (org_id, id)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_wecom_customer_contact_corp ON wecom_customer_contact (org_id, corp_id)");
            } catch (Exception ignored) {
                // 索引失败不影响建表
            }
            backfillAccessConfig();
            backfillContactCorpId();
            backfillStaffCorpId();
            try {
                jdbcTemplate.execute("CREATE UNIQUE INDEX IF NOT EXISTS uk_wecom_access_corp ON wecom_access_config (corp_id)");
            } catch (Exception e) {
                log.warn("wecom access corp unique index skipped: {}", e.getMessage());
            }
            log.info("wecom access center schema ready");
        } catch (Exception e) {
            log.warn("wecom access center schema create failed: {}", e.getMessage());
        }
    }

    private void backfillAccessConfig() {
        try {
            jdbcTemplate.update("INSERT INTO wecom_access_config (org_id, corp_id, access_mode, mode, status, enabled, version, created_at, updated_at) "
                    + "SELECT w.org_id, w.corp_id, COALESCE(NULLIF(w.access_mode, ''), 'SELF'), COALESCE(NULLIF(w.mode, ''), 'WECOM'), "
                    + "CASE WHEN w.access_mode = 'PROVIDER' THEN (CASE WHEN p.id IS NULL THEN 'PENDING' ELSE 'ACTIVE' END) ELSE 'ACTIVE' END, "
                    + "COALESCE(w.enabled, 1), 1, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP "
                    + "FROM wecom_config w LEFT JOIN wecom_provider_auth p ON p.org_id = w.org_id AND p.status = 'ACTIVE' "
                    + "WHERE w.id IN (SELECT MIN(id) FROM wecom_config GROUP BY org_id) "
                    + "AND NOT EXISTS (SELECT 1 FROM wecom_access_config a WHERE a.org_id = w.org_id)");
        } catch (Exception e) {
            log.warn("wecom access config backfill skipped: {}", e.getMessage());
        }
    }

    private void backfillContactCorpId() {
        try {
            List<Map<String, Object>> configs = jdbcTemplate.queryForList(
                    "SELECT org_id, corp_id FROM wecom_customer_config WHERE corp_id IS NOT NULL AND corp_id <> ''");
            for (Map<String, Object> row : configs) {
                Object orgId = row.get("org_id");
                Object corpId = row.get("corp_id");
                if (orgId == null || corpId == null) {
                    continue;
                }
                jdbcTemplate.update("UPDATE wecom_customer_contact SET corp_id = ? "
                                + "WHERE org_id = ? AND (corp_id IS NULL OR corp_id = '')",
                        String.valueOf(corpId), orgId);
            }
        } catch (Exception e) {
            log.warn("wecom customer contact corp backfill skipped: {}", e.getMessage());
        }
    }

    private void backfillStaffCorpId() {
        try {
            List<Map<String, Object>> configs = jdbcTemplate.queryForList(
                    "SELECT org_id, corp_id FROM wecom_config WHERE corp_id IS NOT NULL AND corp_id <> ''");
            for (Map<String, Object> row : configs) {
                Object orgId = row.get("org_id");
                Object corpId = row.get("corp_id");
                if (orgId == null || corpId == null) {
                    continue;
                }
                jdbcTemplate.update("UPDATE sys_user SET wecom_corp_id = ? "
                                + "WHERE org_id = ? AND wecom_userid IS NOT NULL AND wecom_userid <> '' "
                                + "AND (wecom_corp_id IS NULL OR wecom_corp_id = '')",
                        String.valueOf(corpId), orgId);
            }
        } catch (Exception e) {
            log.warn("wecom staff corp backfill skipped: {}", e.getMessage());
        }
    }
}
