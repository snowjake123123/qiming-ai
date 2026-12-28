package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 微信客服会话模块：按企业主体隔离会话/消息/客服账号，并新增按登录人的会话状态（置顶/免打扰/重要/标记未读/软删除/备注）。
 */
@Slf4j
@Component
@Order(91)
@RequiredArgsConstructor
public class WecomConversationSchemaMigration implements ApplicationRunner {

    private static final String LEGACY = "LEGACY";

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            alterQuietly("ALTER TABLE wecom_conversation ADD COLUMN corp_id VARCHAR(64)");
            alterQuietly("ALTER TABLE wecom_conversation ADD COLUMN access_mode VARCHAR(16)");
            alterQuietly("ALTER TABLE wecom_message ADD COLUMN corp_id VARCHAR(64)");
            alterQuietly("ALTER TABLE wecom_message ADD COLUMN access_mode VARCHAR(16)");
            alterQuietly("ALTER TABLE wecom_kf ADD COLUMN corp_id VARCHAR(64)");
            alterQuietly("ALTER TABLE wecom_kf ADD COLUMN access_mode VARCHAR(16)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS wecom_conversation_user_state ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "user_id BIGINT NOT NULL,"
                    + "corp_id VARCHAR(64) DEFAULT '',"
                    + "external_user_id VARCHAR(128) NOT NULL,"
                    + "open_kf_id VARCHAR(64) DEFAULT '',"
                    + "pinned TINYINT DEFAULT 0,"
                    + "pinned_at DATETIME,"
                    + "muted TINYINT DEFAULT 0,"
                    + "important TINYINT DEFAULT 0,"
                    + "marked_unread TINYINT DEFAULT 0,"
                    + "hidden_at DATETIME,"
                    + "remark VARCHAR(200),"
                    + "created_at DATETIME,"
                    + "updated_at DATETIME,"
                    + "CONSTRAINT uk_wecom_conv_user_state UNIQUE (org_id, user_id, corp_id, external_user_id, open_kf_id))");
            try {
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_wecom_conv_subject ON wecom_conversation (org_id, corp_id, open_kf_id)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_wecom_msg_subject ON wecom_message (org_id, corp_id, open_kf_id)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_wecom_conv_state_user ON wecom_conversation_user_state (org_id, user_id)");
            } catch (Exception ignored) {
                // 索引失败不影响建表
            }
            backfillSubject();
            log.info("wecom conversation subject schema ready");
        } catch (Exception e) {
            log.warn("wecom conversation subject schema migration failed: {}", e.getMessage());
        }
    }

    private void alterQuietly(String sql) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception ignored) {
            // 列已存在
        }
    }

    private void backfillSubject() {
        try {
            // 1) 当前主体：优先统一接入配置，其次旧 wecom_config
            Map<Long, String[]> subjects = new LinkedHashMap<>();
            for (Map<String, Object> row : jdbcTemplate.queryForList(
                    "SELECT org_id, corp_id, COALESCE(NULLIF(access_mode, ''), 'SELF') AS access_mode FROM wecom_access_config")) {
                Long orgId = longValue(row.get("org_id"));
                if (orgId != null) {
                    subjects.put(orgId, new String[]{safe(row.get("corp_id")), safe(row.get("access_mode"), "SELF")});
                }
            }
            for (Map<String, Object> row : jdbcTemplate.queryForList(
                    "SELECT org_id, corp_id, COALESCE(NULLIF(access_mode, ''), 'SELF') AS access_mode FROM wecom_config "
                            + "WHERE id IN (SELECT MIN(id) FROM wecom_config GROUP BY org_id)")) {
                Long orgId = longValue(row.get("org_id"));
                if (orgId == null) {
                    continue;
                }
                String corp = safe(row.get("corp_id"));
                String mode = safe(row.get("access_mode"), "SELF");
                String[] existing = subjects.get(orgId);
                if (existing == null || existing[0].isBlank()) {
                    subjects.put(orgId, new String[]{corp, mode});
                }
            }
            // 2) 客服账号回填主体：启用中的账号归当前主体，历史停用账号归 LEGACY
            for (Map.Entry<Long, String[]> entry : subjects.entrySet()) {
                Long orgId = entry.getKey();
                String corpId = entry.getValue()[0].isBlank() ? LEGACY : entry.getValue()[0];
                String mode = entry.getValue()[1];
                jdbcTemplate.update("UPDATE wecom_kf SET corp_id = ?, access_mode = ? "
                                + "WHERE org_id = ? AND (corp_id IS NULL OR corp_id = '') "
                                + "AND (disabled IS NULL OR disabled = 0)",
                        corpId, mode, orgId);
                jdbcTemplate.update("UPDATE wecom_kf SET corp_id = ?, access_mode = ? "
                                + "WHERE org_id = ? AND (corp_id IS NULL OR corp_id = '') AND disabled = 1",
                        LEGACY, LEGACY, orgId);
            }
            jdbcTemplate.update("UPDATE wecom_kf SET corp_id = ?, access_mode = ? WHERE corp_id IS NULL OR corp_id = ''",
                    LEGACY, LEGACY);
            // 3) 会话/消息按 open_kf_id 所属客服账号回填；找不到账号的历史数据标记 LEGACY
            Map<String, String[]> kfSubject = new LinkedHashMap<>();
            for (Map<String, Object> row : jdbcTemplate.queryForList(
                    "SELECT org_id, open_kf_id, corp_id, access_mode FROM wecom_kf")) {
                String key = longValue(row.get("org_id")) + "|" + safe(row.get("open_kf_id"));
                String corp = safe(row.get("corp_id"));
                String mode = safe(row.get("access_mode"));
                kfSubject.put(key, new String[]{corp.isBlank() ? LEGACY : corp, mode.isBlank() ? LEGACY : mode});
            }
            for (Map<String, Object> row : jdbcTemplate.queryForList(
                    "SELECT id, org_id, open_kf_id FROM wecom_conversation WHERE corp_id IS NULL OR corp_id = ''")) {
                Long orgId = longValue(row.get("org_id"));
                String openKfId = safe(row.get("open_kf_id"));
                String[] subject = kfSubject.get(orgId + "|" + openKfId);
                String corp = subject == null ? LEGACY : subject[0];
                String mode = subject == null ? LEGACY : subject[1];
                jdbcTemplate.update("UPDATE wecom_conversation SET corp_id = ?, access_mode = ? WHERE id = ?",
                        corp, mode, row.get("id"));
            }
            for (Map<String, Object> row : jdbcTemplate.queryForList(
                    "SELECT DISTINCT org_id, open_kf_id FROM wecom_message WHERE corp_id IS NULL OR corp_id = ''")) {
                Long orgId = longValue(row.get("org_id"));
                String openKfId = safe(row.get("open_kf_id"));
                String[] subject = kfSubject.get(orgId + "|" + openKfId);
                String corp = subject == null ? LEGACY : subject[0];
                String mode = subject == null ? LEGACY : subject[1];
                jdbcTemplate.update("UPDATE wecom_message SET corp_id = ?, access_mode = ? "
                                + "WHERE org_id = ? AND COALESCE(open_kf_id, '') = ? AND (corp_id IS NULL OR corp_id = '')",
                        corp, mode, orgId, openKfId);
            }
        } catch (Exception e) {
            log.warn("wecom conversation subject backfill skipped: {}", e.getMessage());
        }
    }

    private Long longValue(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return Long.valueOf(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String safe(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private String safe(Object value, String fallback) {
        String text = safe(value);
        return text.isBlank() ? fallback : text;
    }
}
