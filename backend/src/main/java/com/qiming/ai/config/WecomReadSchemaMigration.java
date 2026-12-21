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
 * 建表、唯一索引、状态字段都是会话查询的前置条件，迁移失败直接让启动失败，不做静默降级。
 */
@Slf4j
@Component
@Order(2)
@RequiredArgsConstructor
public class WecomReadSchemaMigration implements ApplicationRunner {

    private static final String READ_TABLE = "wecom_conversation_read";
    private static final String READ_INDEX = "uk_conv_read";

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        boolean fresh = !tableExists(READ_TABLE);
        if (fresh) {
            createReadTable();
        }
        // 唯一索引是并发 upsert 的兜底：缺索引会写出重复水位，必须补齐，补不上就让启动失败
        ensureUniqueIndex();
        // 会话状态字段：缺失时 /api/wecom/conversations 会整体 500，必须建成功
        ensureReplyStatusColumn();
        // schema.sql 在 H2 下会先建好空表，所以不能只看 fresh：表在但还没有任何水位时也要播种，
        // 否则老库升级后每个人的历史消息会全部变成未读红点
        if (fresh || tableIsEmpty(READ_TABLE)) {
            seedExistingWatermarks();
        }
    }

    private boolean tableIsEmpty(String table) {
        try {
            Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
            return count == null || count == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private void createReadTable() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS " + READ_TABLE + " ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "user_id BIGINT NOT NULL,"
                    + "external_user_id VARCHAR(64) NOT NULL,"
                    + "last_read_message_id BIGINT NOT NULL DEFAULT 0,"
                    + "last_read_at DATETIME,"
                    + "created_at DATETIME,"
                    + "updated_at DATETIME)");
            log.info("wecom conversation read table created");
        } catch (Exception e) {
            if (tableExists(READ_TABLE)) {
                log.warn("wecom conversation read table already exists after failed create: {}", e.getMessage());
                return;
            }
            log.error("wecom conversation read table create failed", e);
            throw new IllegalStateException("企微已读水位表创建失败", e);
        }
        if (!tableExists(READ_TABLE)) {
            log.error("wecom conversation read table missing after create");
            throw new IllegalStateException("企微已读水位表创建后仍不存在");
        }
    }

    /**
     * 唯一索引可能因为重复执行 / 并发启动已存在：先查后建，建失败再查一次，两次都确认不到才报错
     */
    private void ensureUniqueIndex() {
        if (!tableExists(READ_TABLE)) {
            log.error("wecom conversation read table missing, cannot ensure unique index");
            throw new IllegalStateException("企微已读水位表不存在，无法创建唯一索引");
        }
        if (indexExists(READ_TABLE, READ_INDEX)) {
            return;
        }
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                jdbcTemplate.execute("CREATE UNIQUE INDEX " + READ_INDEX + " ON " + READ_TABLE
                        + " (org_id, user_id, external_user_id)");
                log.info("wecom conversation read unique index created");
                return;
            } catch (Exception e) {
                if (indexExists(READ_TABLE, READ_INDEX)) {
                    log.warn("wecom conversation read unique index already exists: {}", e.getMessage());
                    return;
                }
                log.warn("wecom conversation read unique index create attempt {} failed: {}", attempt, e.getMessage());
            }
        }
        log.error("wecom conversation read unique index missing after retries, concurrent upsert is unsafe");
        throw new IllegalStateException("企微已读水位唯一索引创建失败");
    }

    private void ensureReplyStatusColumn() {
        if (!tableExists("wecom_conversation")) {
            // 空库还没初始化业务表时不必迁移，schema.sql 会带上该字段
            log.warn("wecom_conversation table not found, skip reply_status migration");
            return;
        }
        if (columnExists("wecom_conversation", "reply_status")) {
            return;
        }
        try {
            jdbcTemplate.execute("ALTER TABLE wecom_conversation ADD COLUMN reply_status VARCHAR(16)");
            log.info("wecom conversation reply_status column created");
        } catch (Exception e) {
            // 并发启动时另一个实例可能已经加上，回查确认；仍缺失说明迁移真的失败，让启动失败而不是静默 500
            if (columnExists("wecom_conversation", "reply_status")) {
                log.warn("wecom conversation reply_status column already present: {}", e.getMessage());
                return;
            }
            log.error("wecom conversation reply_status column migration failed, conversation queries would fail", e);
            throw new IllegalStateException("企微会话 reply_status 字段迁移失败", e);
        }
    }

    /**
     * 升级前「已读」是机构级共享的，无法还原到个人，统一按升级时刻的最新消息作为起点。
     * 播种失败只影响历史水位（列表首次访问有 ensureBaseline 兜底），但必须留下可见的 error 日志
     */
    private void seedExistingWatermarks() {
        try {
            int inserted = jdbcTemplate.update("INSERT INTO " + READ_TABLE + " "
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
            log.error("wecom read watermark seed failed, wait for list ensureBaseline fallback", e);
        }
    }

    private boolean tableExists(String table) {
        try {
            jdbcTemplate.query("SELECT COUNT(*) FROM " + table, rs -> { });
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean columnExists(String table, String column) {
        try {
            jdbcTemplate.query("SELECT " + column + " FROM " + table + " WHERE 1 = 0", rs -> { });
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * MySQL 8 用 information_schema.statistics，H2 用 information_schema.indexes：
     * 两个都查，任一确认存在即视为已建，避免重复执行时误报失败
     */
    private boolean indexExists(String table, String index) {
        Boolean mysql = queryCountQuietly("SELECT COUNT(*) FROM information_schema.statistics "
                + "WHERE table_schema = DATABASE() AND table_name = ? AND index_name = ?", table, index);
        if (Boolean.TRUE.equals(mysql)) {
            return true;
        }
        Boolean h2 = queryCountQuietly("SELECT COUNT(*) FROM information_schema.indexes "
                + "WHERE LOWER(table_name) = LOWER(?) AND LOWER(index_name) = LOWER(?)", table, index);
        return Boolean.TRUE.equals(h2);
    }

    private Boolean queryCountQuietly(String sql, Object... args) {
        try {
            Long count = jdbcTemplate.queryForObject(sql, Long.class, args);
            return count != null && count > 0;
        } catch (Exception e) {
            log.debug("index check skipped: {}", e.getMessage());
            return null;
        }
    }
}
