package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 企微会话已读改成「个人水位」：新增 wecom_conversation_read，并给会话补一个「待回复 / AI 已回 / 已回复」状态。
 * 老库首次升级时把每个人的水位初始化到当前最新消息，避免历史消息一次性变成未读红点。
 */
@Slf4j
@Component
@Order(2)
@RequiredArgsConstructor
public class WecomReadSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        boolean fresh = !tableExists("wecom_conversation_read");
        if (fresh && !createReadTable()) {
            return;
        }
        if (fresh) {
            seedExistingWatermarks();
        }
        // 会话状态字段：H2 / MySQL 重复执行时抛字段已存在，忽略即可。
        // 老会话保持 NULL（不显示状态），新消息进入后会重新写入
        try {
            jdbcTemplate.execute("ALTER TABLE wecom_conversation ADD COLUMN reply_status VARCHAR(16)");
        } catch (Exception e) {
            log.debug("wecom reply_status column already present: {}", e.getMessage());
        }
    }

    private boolean createReadTable() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS wecom_conversation_read ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "user_id BIGINT NOT NULL,"
                    + "external_user_id VARCHAR(64) NOT NULL,"
                    + "last_read_message_id BIGINT NOT NULL DEFAULT 0,"
                    + "last_read_at DATETIME,"
                    + "created_at DATETIME,"
                    + "updated_at DATETIME)");
            jdbcTemplate.execute("CREATE UNIQUE INDEX uk_conv_read ON wecom_conversation_read "
                    + "(org_id, user_id, external_user_id)");
            log.info("wecom conversation read table created");
            return true;
        } catch (Exception e) {
            log.warn("wecom conversation read table create failed: {}", e.getMessage());
            return false;
        }
    }

    /**
     * 升级前「已读」是机构级共享的，无法还原到个人，统一按升级时刻的最新消息作为起点
     */
    private void seedExistingWatermarks() {
        try {
            int inserted = jdbcTemplate.update("INSERT INTO wecom_conversation_read "
                    + "(org_id, user_id, external_user_id, last_read_message_id, last_read_at, created_at, updated_at) "
                    + "SELECT x.org_id, x.user_id, x.external_user_id, x.max_id, CURRENT_TIMESTAMP, "
                    + "CURRENT_TIMESTAMP, CURRENT_TIMESTAMP FROM ("
                    + "SELECT c.org_id AS org_id, u.id AS user_id, c.external_user_id AS external_user_id, "
                    + "MAX(COALESCE((SELECT MAX(m.id) FROM wecom_message m "
                    + "WHERE m.org_id = c.org_id AND m.external_user_id = c.external_user_id), 0)) AS max_id "
                    + "FROM wecom_conversation c JOIN sys_user u ON u.org_id = c.org_id "
                    + "GROUP BY c.org_id, u.id, c.external_user_id) x");
            log.info("wecom read watermark seeded for {} user-customer pairs", inserted);
        } catch (Exception e) {
            log.warn("wecom read watermark seed skipped: {}", e.getMessage());
        }
    }

    private boolean tableExists(String table) {
        try {
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
