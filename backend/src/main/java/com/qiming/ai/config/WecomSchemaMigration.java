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
                new Column("wecom_config", "auto_reply_fresh_minutes", "ALTER TABLE wecom_config ADD COLUMN auto_reply_fresh_minutes INT DEFAULT 10"),
                new Column("wecom_config", "human_delay", "ALTER TABLE wecom_config ADD COLUMN human_delay TINYINT DEFAULT 1"),
                new Column("wecom_config", "ai_suggest", "ALTER TABLE wecom_config ADD COLUMN ai_suggest TINYINT DEFAULT 1"),
                new Column("wecom_config", "welcome_message", "ALTER TABLE wecom_config ADD COLUMN welcome_message VARCHAR(500)"),
                new Column("wecom_config", "app_secret", "ALTER TABLE wecom_config ADD COLUMN app_secret VARCHAR(160)"),
                new Column("wecom_config", "callback_url", "ALTER TABLE wecom_config ADD COLUMN callback_url VARCHAR(300)"),
                new Column("wecom_config", "mode", "ALTER TABLE wecom_config ADD COLUMN mode VARCHAR(16) DEFAULT 'WECOM'"),
                new Column("wecom_config", "access_mode", "ALTER TABLE wecom_config ADD COLUMN access_mode VARCHAR(16) DEFAULT 'SELF'"),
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
                new Column("wecom_kf", "handoff_agent_id", "ALTER TABLE wecom_kf ADD COLUMN handoff_agent_id BIGINT"),
                new Column("wecom_kf", "disabled", "ALTER TABLE wecom_kf ADD COLUMN disabled TINYINT DEFAULT 0"),
                new Column("wecom_provider_config", "cancel_data_policy", "ALTER TABLE wecom_provider_config ADD COLUMN cancel_data_policy VARCHAR(16) DEFAULT 'DELETE'"),
                new Column("wecom_provider_config", "alert_webhook", "ALTER TABLE wecom_provider_config ADD COLUMN alert_webhook VARCHAR(500)"),
                new Column("wecom_provider_config", "suite_token_refreshed_at", "ALTER TABLE wecom_provider_config ADD COLUMN suite_token_refreshed_at DATETIME"),
                new Column("wecom_provider_config", "suite_token_last_error_code", "ALTER TABLE wecom_provider_config ADD COLUMN suite_token_last_error_code VARCHAR(32)"),
                new Column("wecom_provider_config", "suite_token_last_error_msg", "ALTER TABLE wecom_provider_config ADD COLUMN suite_token_last_error_msg VARCHAR(500)"),
                new Column("wecom_provider_config", "suite_token_last_error_at", "ALTER TABLE wecom_provider_config ADD COLUMN suite_token_last_error_at DATETIME"),
                new Column("wecom_provider_auth", "enterprise_side_pending", "ALTER TABLE wecom_provider_auth ADD COLUMN enterprise_side_pending TINYINT DEFAULT 0"),
                new Column("wecom_provider_auth", "data_policy", "ALTER TABLE wecom_provider_auth ADD COLUMN data_policy VARCHAR(16) DEFAULT 'DELETE'"),
                new Column("wecom_provider_auth", "cleanup_status", "ALTER TABLE wecom_provider_auth ADD COLUMN cleanup_status VARCHAR(16) DEFAULT 'NONE'"),
                new Column("wecom_provider_auth", "cleanup_at", "ALTER TABLE wecom_provider_auth ADD COLUMN cleanup_at DATETIME"),
                new Column("wecom_provider_auth", "last_error", "ALTER TABLE wecom_provider_auth ADD COLUMN last_error VARCHAR(300)"),
                new Column("wecom_group_send_task", "confirmed_count", "ALTER TABLE wecom_group_send_task ADD COLUMN confirmed_count INT DEFAULT 0")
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
        widenProviderSecretColumns();
        rebuildConversationUniqueKey();
        rebuildMessageUniqueKey();
        ensureKfUniqueKey();
        cleanupRetiredCancelPolicyData();
        cleanupInvalidWelcomeMessage();
        normalizeWecomAuditActions();
    }

    /** 把历史审计日志里笼统的「新增企微」按业务路径细化为可读动作名（只修正仍为通用名的旧记录） */
    private void normalizeWecomAuditActions() {
        String[][] rules = {
                {"/api/wecom/read", "标记会话已读"},
                {"/api/wecom/read-all", "全部标记已读"},
                {"/api/wecom/analyze", "AI 分析会话"},
                {"/api/wecom/sync", "同步微信客服账号"},
                {"/api/wecom/test", "测试企微连接"},
                {"/api/wecom/ai-preview", "AI 试聊预览"},
                {"/api/wecom/service-state", "查询会话状态"},
                {"/api/wecom/quality/precheck", "风险词预检"},
                {"/api/wecom/send", "发送企微消息"},
                {"/api/wecom/send-media", "发送企微图片/文件"},
                {"/api/wecom/config", "修改企微配置"},
                {"/api/wecom/kf-accounts/ai", "修改客服 AI 配置"},
                {"/api/wecom/conversations/%/ai-suggestions", "生成 AI 建议"},
                {"/api/wecom/conversations/%/memory", "刷新 AI 客户记忆"},
                {"/api/wecom/conversations/%/bind", "关联线索"},
                {"/api/wecom/conversations/%/business-card", "发送企业微信名片"},
                {"/api/wecom/conversations/%/handoff/claim", "认领会话"},
                {"/api/wecom/conversations/%/handoff/assign", "分配或转交人工"},
                {"/api/wecom/conversations/%/handoff/close", "结束人工接待"},
                {"/api/wecom/conversations/%/handoff/resume", "交回 AI 接待"},
                {"/api/wecom/students/%/push-reminder", "推送学员提醒"},
                {"/api/wecom/students/%/bind", "关联学员"},
                {"/api/wecom/kf-accounts/%/servicers", "维护客服接待人员"},
                {"/api/wecom/kf-accounts/link", "生成客服链接"},
                {"/api/wecom/provider/config", "修改服务商配置"},
                {"/api/wecom/provider/switch", "切换接入方式"},
                {"/api/wecom/provider/auth-link", "生成服务商授权链接"},
                {"/api/wecom/provider/sync-accounts", "同步服务商客服账号"},
                {"/api/wecom/provider/auths/%/disable", "停用服务商授权"},
                {"/api/wecom/provider/auths/%/sync-accounts", "批量同步客服账号"},
                {"/api/wecom/provider/auths/%/cleanup", "清理授权数据"},
                {"/api/wecom/provider/events/%/replay", "重放回调事件"},
                {"/api/wecom/provider/refresh-suite-token", "刷新服务商 token"},
                {"/api/wecom/provider/enterprise-side-done", "确认企业侧处理完成"},
                {"/api/parent/active-child", "切换当前孩子"},
                {"/api/parent/bind-refresh", "刷新家长绑定"},
                {"/api/parent/checkins", "家长提交打卡"},
                {"/api/parent/orders/%/cancel", "家长取消未开课订单"},
                {"/api/parent/quizzes/generate", "生成学习测验"},
                {"/api/parent/quizzes/%/voice-score", "测验语音评分"},
                {"/api/parent/quizzes/%/voice-score-audio", "测验语音评分"},
                {"/api/parent/quizzes/%/submit", "提交学习测验"},
                {"/api/parent/messages/%/read", "标记家长消息已读"},
                {"/api/parent/messages/read-all", "全部标记家长消息已读"}
        };
        // 旧记录里既可能有企微通用的「新增/修改/删除/操作企微」，也可能落到兜底的「新增/修改/删除/操作数据」
        String genericActions = "'新增企微','修改企微','删除企微','操作企微',"
                + "'新增微信客服','修改微信客服','删除微信客服','操作微信客服',"
                + "'新增数据','修改数据','删除数据','操作数据'";
        int total = 0;
        for (String[] rule : rules) {
            try {
                String path = rule[0];
                String action = rule[1];
                if (path.contains("%")) {
                    total += jdbcTemplate.update("UPDATE sys_operation_log SET action = ? "
                            + "WHERE path LIKE ? AND action IN (" + genericActions + ")", action, path);
                } else {
                    total += jdbcTemplate.update("UPDATE sys_operation_log SET action = ? "
                            + "WHERE path = ? AND action IN (" + genericActions + ")", action, path);
                }
            } catch (Exception ignored) {
                // 个别历史表结构/方言差异不影响启动
            }
        }
        if (total > 0) {
            log.info("schema migration: wecom audit actions normalized rows={}", total);
        }
    }

    /**
     * 历史版本曾把欢迎语说明文字「家长首次进入客服会话时自动发送（48 小时内仅可发送一次）」
     * 当成实际欢迎语保存，启动时统一清空所有机构命中的值，避免误发给家长。
     */
    private void cleanupInvalidWelcomeMessage() {
        try {
            int fixed = jdbcTemplate.update("UPDATE wecom_config SET welcome_message = NULL "
                    + "WHERE welcome_message LIKE '%家长首次进入客服会话时自动发送%' "
                    + "AND welcome_message LIKE '%48 小时内仅可发送一次%'");
            if (fixed > 0) {
                log.info("schema migration: invalid welcome_message cleared rows={}", fixed);
            }
        } catch (Exception e) {
            log.warn("schema migration: cleanup invalid welcome_message failed: {}", e.getMessage());
        }
    }

    /**
     * 微信客服官方要求取消授权后删除该企业全部相关数据：
     * 1）历史 REDACT 策略留下的「已脱敏客户」/匿名数据与占位「默认客服」一次性清理；
     * 2）服务商取消授权策略统一迁移为 DELETE。
     */
    private void cleanupRetiredCancelPolicyData() {
        try {
            int messages = jdbcTemplate.update(
                    "DELETE FROM wecom_message WHERE content = ? OR external_user_id LIKE 'anon_%'",
                    "[已按取消授权策略脱敏]");
            int conversations = jdbcTemplate.update(
                    "DELETE FROM wecom_conversation WHERE nickname = ? OR external_user_id LIKE 'anon_%'",
                    "已脱敏客户");
            for (String sql : new String[]{
                    "DELETE FROM wecom_conversation_read WHERE external_user_id LIKE 'anon_%'",
                    "DELETE FROM wecom_ai_link WHERE external_user_id LIKE 'anon_%'",
                    "DELETE FROM wecom_kf WHERE name = '默认客服' AND open_kf_id NOT LIKE 'wk%'"
            }) {
                try {
                    jdbcTemplate.update(sql);
                } catch (Exception ignored) {
                    // 不同版本表结构可能略有差异，单条失败不影响其它清理
                }
            }
            jdbcTemplate.update("UPDATE wecom_provider_config SET cancel_data_policy = 'DELETE' "
                    + "WHERE cancel_data_policy IS NULL OR cancel_data_policy <> 'DELETE'");
            jdbcTemplate.update("UPDATE wecom_provider_auth SET data_policy = 'DELETE' "
                    + "WHERE data_policy IS NULL OR data_policy <> 'DELETE'");
            if (messages > 0 || conversations > 0) {
                log.info("schema migration: retired redacted wecom data removed messages={} conversations={}",
                        messages, conversations);
            }
        } catch (Exception e) {
            log.warn("schema migration: cleanup retired cancel-policy data skipped: {}", e.getMessage());
        }
    }

    /** 服务商凭据改为加密存储后密文更长：扩宽 wecom_provider_config 的凭据列（H2 / MySQL 通用幂等） */
    private void widenProviderSecretColumns() {
        if (!exists("wecom_provider_config")) {
            return;
        }
        widenColumn("wecom_provider_config", "secret", 300);
        widenColumn("wecom_provider_config", "token", 300);
        widenColumn("wecom_provider_config", "encoding_aes_key", 300);
    }

    private void widenColumn(String table, String column, int targetSize) {
        int current = -1;
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();
            try (ResultSet rs = meta.getColumns(connection.getCatalog(), null, "%", "%")) {
                while (rs.next()) {
                    String t = rs.getString("TABLE_NAME");
                    String c = rs.getString("COLUMN_NAME");
                    if (t != null && c != null && t.equalsIgnoreCase(table) && c.equalsIgnoreCase(column)) {
                        current = rs.getInt("COLUMN_SIZE");
                        break;
                    }
                }
            }
        } catch (Exception e) {
            log.warn("schema migration: inspect {}.{} size failed: {}", table, column, e.getMessage());
            return;
        }
        if (current <= 0 || current >= targetSize) {
            return;
        }
        for (String ddl : new String[]{
                "ALTER TABLE " + table + " ALTER COLUMN " + column + " VARCHAR(" + targetSize + ")",
                "ALTER TABLE " + table + " MODIFY COLUMN " + column + " VARCHAR(" + targetSize + ")",
                "ALTER TABLE " + table + " MODIFY " + column + " VARCHAR(" + targetSize + ")"
        }) {
            try {
                jdbcTemplate.execute(ddl);
                log.info("schema migration: {}.{} widened {} -> {}", table, column, current, targetSize);
                return;
            } catch (Exception e) {
                // 逐个尝试 H2 / MySQL 方言
            }
        }
        log.warn("schema migration: widen {}.{} failed", table, column);
    }

    /** 服务商多租户隔离：客服账号唯一维度必须是 (org_id, open_kf_id) */
    private void ensureKfUniqueKey() {
        if (!exists("wecom_kf")) {
            return;
        }
        boolean hasComposite = false;
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();
            java.util.Map<String, java.util.Set<String>> indexColumns = new java.util.LinkedHashMap<>();
            try (ResultSet rs = meta.getIndexInfo(connection.getCatalog(), null, "%", true, false)) {
                while (rs.next()) {
                    String table = rs.getString("TABLE_NAME");
                    if (table == null || !table.equalsIgnoreCase("wecom_kf")) {
                        continue;
                    }
                    String index = rs.getString("INDEX_NAME");
                    String column = rs.getString("COLUMN_NAME");
                    if (index == null || column == null) {
                        continue;
                    }
                    indexColumns.computeIfAbsent(index, key -> new java.util.LinkedHashSet<>())
                            .add(column.toLowerCase());
                }
            }
            for (java.util.Set<String> cols : indexColumns.values()) {
                if (cols.contains("org_id") && cols.contains("open_kf_id")) {
                    hasComposite = true;
                    break;
                }
            }
        } catch (Exception e) {
            log.warn("schema migration: inspect wecom_kf indexes failed: {}", e.getMessage());
        }
        if (hasComposite) {
            return;
        }
        try {
            Integer duplicates = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM (SELECT org_id, open_kf_id FROM wecom_kf "
                            + "GROUP BY org_id, open_kf_id HAVING COUNT(*) > 1) t", Integer.class);
            if (duplicates != null && duplicates > 0) {
                log.warn("schema migration: wecom_kf has {} duplicated (org_id, open_kf_id), skip unique index", duplicates);
                return;
            }
        } catch (Exception e) {
            log.warn("schema migration: check wecom_kf duplicates failed: {}", e.getMessage());
        }
        for (String ddl : new String[]{
                "CREATE UNIQUE INDEX uk_wkf_org_kf ON wecom_kf (org_id, open_kf_id)",
                "ALTER TABLE wecom_kf ADD CONSTRAINT uk_wkf_org_kf UNIQUE (org_id, open_kf_id)"
        }) {
            try {
                jdbcTemplate.execute(ddl);
                log.info("wecom kf unique key ensured on (org_id, open_kf_id)");
                return;
            } catch (Exception e) {
                log.warn("ensure wecom_kf unique key attempt failed: {}", e.getMessage());
            }
        }
    }

    /**
     * 消息去重维度从全局 msg_id 改为 (org_id, msg_id)：
     * 服务商模式下不同企业可能返回相同 msg_id，全局唯一键会误伤跨机构同步。
     */
    private void rebuildMessageUniqueKey() {
        if (!exists("wecom_message")) {
            return;
        }
        boolean hasComposite = false;
        List<String> pureMsgIndexes = new ArrayList<>();
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();
            java.util.Map<String, java.util.Set<String>> indexColumns = new java.util.LinkedHashMap<>();
            try (ResultSet rs = meta.getIndexInfo(connection.getCatalog(), null, "%", true, false)) {
                while (rs.next()) {
                    String table = rs.getString("TABLE_NAME");
                    if (table == null || !table.equalsIgnoreCase("wecom_message")) {
                        continue;
                    }
                    String index = rs.getString("INDEX_NAME");
                    String column = rs.getString("COLUMN_NAME");
                    if (index == null || column == null) {
                        continue;
                    }
                    indexColumns.computeIfAbsent(index, key -> new java.util.LinkedHashSet<>())
                            .add(column.toLowerCase());
                }
            }
            for (java.util.Map.Entry<String, java.util.Set<String>> entry : indexColumns.entrySet()) {
                java.util.Set<String> columns = entry.getValue();
                if (columns.contains("org_id") && columns.contains("msg_id")) {
                    hasComposite = true;
                } else if (columns.contains("msg_id")) {
                    pureMsgIndexes.add(entry.getKey());
                }
            }
        } catch (Exception e) {
            log.warn("schema migration: inspect wecom_message indexes failed: {}", e.getMessage());
        }
        if (hasComposite) {
            return;
        }
        // 先尝试常见的约束/索引名
        for (String ddl : new String[]{
                "ALTER TABLE wecom_message DROP CONSTRAINT IF EXISTS uk_wmsg_id",
                "DROP INDEX IF EXISTS uk_wmsg_id",
                "ALTER TABLE wecom_message DROP INDEX uk_wmsg_id",
                "ALTER TABLE wecom_message DROP CONSTRAINT IF EXISTS uk_wmsg_id_INDEX_4",
                "DROP INDEX IF EXISTS uk_wmsg_id_INDEX_4"
        }) {
            try {
                jdbcTemplate.execute(ddl);
            } catch (Exception ignored) {
                // H2 / MySQL 语法不同，逐个尝试
            }
        }
        for (String index : pureMsgIndexes) {
            String base = index.replaceAll("(?i)_INDEX_\\d+$", "");
            for (String ddl : new String[]{
                    "DROP INDEX IF EXISTS " + index,
                    "ALTER TABLE wecom_message DROP CONSTRAINT IF EXISTS " + base,
                    "ALTER TABLE wecom_message DROP CONSTRAINT IF EXISTS " + index,
                    "ALTER TABLE wecom_message DROP INDEX " + index
            }) {
                try {
                    jdbcTemplate.execute(ddl);
                } catch (Exception ignored) {
                    // 忽略不支持的语法，继续尝试
                }
            }
        }
        for (String ddl : new String[]{
                "CREATE UNIQUE INDEX uk_wmsg_org_msg ON wecom_message (org_id, msg_id)",
                "ALTER TABLE wecom_message ADD CONSTRAINT uk_wmsg_org_msg UNIQUE (org_id, msg_id)"
        }) {
            try {
                jdbcTemplate.execute(ddl);
                log.info("wecom message unique key rebuilt on (org_id, msg_id)");
                return;
            } catch (Exception e) {
                log.warn("rebuild message unique key attempt failed: {}", e.getMessage());
            }
        }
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
        // 微信客服独立版服务商（帮助其他企业管理微信客服）
        createQuietly("CREATE TABLE IF NOT EXISTS wecom_provider_config ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "suite_id VARCHAR(64),"
                + "secret VARCHAR(300),"
                + "token VARCHAR(300),"
                + "encoding_aes_key VARCHAR(300),"
                + "data_callback_url VARCHAR(300),"
                + "command_callback_url VARCHAR(300),"
                + "suite_ticket VARCHAR(500),"
                + "suite_ticket_at DATETIME,"
                + "suite_access_token VARCHAR(600),"
                + "suite_token_expire_at DATETIME,"
                + "suite_token_refreshed_at DATETIME,"
                + "suite_token_last_error_code VARCHAR(32),"
                + "suite_token_last_error_msg VARCHAR(500),"
                + "suite_token_last_error_at DATETIME,"
                + "cancel_data_policy VARCHAR(16) DEFAULT 'DELETE',"
                + "alert_webhook VARCHAR(500),"
                + "enabled TINYINT DEFAULT 1,"
                + "created_at DATETIME,"
                + "updated_at DATETIME)");
        createQuietly("CREATE TABLE IF NOT EXISTS wecom_provider_auth ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT,"
                + "authorized_corp_id VARCHAR(64),"
                + "corp_name VARCHAR(200),"
                + "permanent_code VARCHAR(500),"
                + "corp_access_token VARCHAR(600),"
                + "corp_token_expire_at DATETIME,"
                + "status VARCHAR(16) DEFAULT 'ACTIVE',"
                + "enterprise_side_pending TINYINT DEFAULT 0,"
                + "data_policy VARCHAR(16) DEFAULT 'DELETE',"
                + "cleanup_status VARCHAR(16) DEFAULT 'NONE',"
                + "cleanup_at DATETIME,"
                + "last_error VARCHAR(300),"
                + "auth_time DATETIME,"
                + "last_refresh_at DATETIME,"
                + "created_at DATETIME,"
                + "updated_at DATETIME,"
                + "CONSTRAINT uk_provider_auth_corp UNIQUE (authorized_corp_id))");
        createQuietly("CREATE TABLE IF NOT EXISTS wecom_provider_state ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "state VARCHAR(128) NOT NULL,"
                + "org_id BIGINT,"
                + "pre_auth_code VARCHAR(600),"
                + "pre_auth_expire_at DATETIME,"
                + "created_by BIGINT,"
                + "used_at DATETIME,"
                + "created_at DATETIME,"
                + "expires_at DATETIME,"
                + "CONSTRAINT uk_provider_state UNIQUE (state))");
        createQuietly("CREATE TABLE IF NOT EXISTS wecom_provider_event ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "event_key VARCHAR(160) NOT NULL,"
                + "event_type VARCHAR(64),"
                + "payload TEXT,"
                + "status VARCHAR(16) DEFAULT 'PENDING',"
                + "retry_count INT DEFAULT 0,"
                + "next_retry_at DATETIME,"
                + "error VARCHAR(500),"
                + "created_at DATETIME,"
                + "updated_at DATETIME,"
                + "CONSTRAINT uk_provider_event_key UNIQUE (event_key))");
        // 企业微信「客户联系 / 群发」：独立配置、客户关系、回调事件、群发任务及结果
        createQuietly("CREATE TABLE IF NOT EXISTS wecom_customer_config ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "access_mode VARCHAR(16) DEFAULT 'SELF',"
                + "permission_status VARCHAR(24),"
                + "scope_status VARCHAR(24),"
                + "last_error VARCHAR(500),"
                + "corp_id VARCHAR(64),"
                + "contact_secret VARCHAR(160),"
                + "token VARCHAR(64),"
                + "encoding_aes_key VARCHAR(64),"
                + "callback_url VARCHAR(300),"
                + "enabled TINYINT DEFAULT 0,"
                + "welcome_enabled TINYINT DEFAULT 1,"
                + "welcome_text VARCHAR(500),"
                + "welcome_link VARCHAR(500),"
                + "last_sync_at DATETIME,"
                + "created_at DATETIME,"
                + "updated_at DATETIME,"
                + "CONSTRAINT uk_wc_config_org UNIQUE (org_id))");
        createQuietly("CREATE TABLE IF NOT EXISTS wecom_customer_contact ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "access_mode VARCHAR(16) DEFAULT 'SELF',"
                + "external_user_id VARCHAR(80) NOT NULL,"
                + "staff_user_id VARCHAR(64) NOT NULL,"
                + "staff_id BIGINT,"
                + "lead_id BIGINT,"
                + "channel_id BIGINT,"
                + "channel_code VARCHAR(64),"
                + "state VARCHAR(120),"
                + "add_way INT,"
                + "name VARCHAR(80),"
                + "phone VARCHAR(32),"
                + "public_token VARCHAR(64),"
                + "welcome_status VARCHAR(16),"
                + "welcome_error VARCHAR(300),"
                + "welcome_at DATETIME,"
                + "last_interaction_at DATETIME,"
                + "add_time DATETIME,"
                + "status VARCHAR(20) DEFAULT 'ACTIVE',"
                + "tags_json VARCHAR(1000),"
                + "last_group_send_at DATETIME,"
                + "last_sync_at DATETIME,"
                + "created_at DATETIME,"
                + "updated_at DATETIME,"
                + "CONSTRAINT uk_wc_contact UNIQUE (org_id, access_mode, external_user_id, staff_user_id))");
        createQuietly("CREATE TABLE IF NOT EXISTS wecom_customer_event ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "event_key VARCHAR(200) NOT NULL,"
                + "event_type VARCHAR(64),"
                + "change_type VARCHAR(64),"
                + "external_user_id VARCHAR(80),"
                + "staff_user_id VARCHAR(64),"
                + "channel_code VARCHAR(120),"
                + "payload TEXT,"
                + "created_at DATETIME,"
                + "CONSTRAINT uk_wc_event UNIQUE (org_id, event_key))");
        createQuietly("CREATE TABLE IF NOT EXISTS wecom_group_send_task ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "msg_id VARCHAR(120),"
                + "sender_user_id VARCHAR(64),"
                + "sender_id BIGINT,"
                + "title VARCHAR(200),"
                + "content VARCHAR(1000),"
                + "link_url VARCHAR(500),"
                + "link_title VARCHAR(120),"
                + "pic_url VARCHAR(500),"
                + "status VARCHAR(24) DEFAULT 'WAITING_STAFF_CONFIRM',"
                + "total_count INT DEFAULT 0,"
                + "confirmed_count INT DEFAULT 0,"
                + "sent_count INT DEFAULT 0,"
                + "failed_count INT DEFAULT 0,"
                + "pending_count INT DEFAULT 0,"
                + "fail_list_json TEXT,"
                + "expire_at DATETIME,"
                + "created_by BIGINT,"
                + "created_at DATETIME,"
                + "updated_at DATETIME)");
        createQuietly("CREATE TABLE IF NOT EXISTS wecom_group_send_result ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "task_id BIGINT NOT NULL,"
                + "external_user_id VARCHAR(80) NOT NULL,"
                + "lead_id BIGINT,"
                + "staff_user_id VARCHAR(64),"
                + "send_status VARCHAR(16) DEFAULT 'PENDING',"
                + "provider_status INT,"
                + "fail_reason VARCHAR(300),"
                + "sent_at DATETIME,"
                + "raw_json TEXT,"
                + "created_at DATETIME,"
                + "updated_at DATETIME)");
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
