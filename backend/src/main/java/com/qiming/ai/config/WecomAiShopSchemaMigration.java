package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 企微 AI 报名商城知识源与自助报名链路：
 * 客服绑定校区、试听邀约记录 AI 来源与使用上限、试听单回连会话，以及链接发送台账。
 */
@Slf4j
@Component
@Order(75)
@RequiredArgsConstructor
public class WecomAiShopSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        // 客服绑定校区：决定 AI 发链接时默认承接校区
        alter("ALTER TABLE wecom_kf ADD COLUMN campus_id BIGINT", "wecom_kf.campus_id");

        // 试听邀约：AI 生成链接的来源标记、使用上限、会话与归属顾问
        alter("ALTER TABLE edu_trial_invite ADD COLUMN source VARCHAR(24)", "edu_trial_invite.source");
        alter("ALTER TABLE edu_trial_invite ADD COLUMN used_limit INT", "edu_trial_invite.used_limit");
        alter("ALTER TABLE edu_trial_invite ADD COLUMN wecom_external_user_id VARCHAR(64)",
                "edu_trial_invite.wecom_external_user_id");
        alter("ALTER TABLE edu_trial_invite ADD COLUMN owner_id BIGINT", "edu_trial_invite.owner_id");

        // 试听单：来源标记与会话 external_user_id，便于回连线索
        alter("ALTER TABLE edu_trial ADD COLUMN source VARCHAR(24)", "edu_trial.source");
        alter("ALTER TABLE edu_trial ADD COLUMN wecom_external_user_id VARCHAR(64)",
                "edu_trial.wecom_external_user_id");

        createAiLinkTable();
        log.info("wecom ai shop schema ready");
    }

    private void createAiLinkTable() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS wecom_ai_link ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "conversation_id BIGINT,"
                    + "external_user_id VARCHAR(64) NOT NULL,"
                    + "open_kf_id VARCHAR(64),"
                    + "lead_id BIGINT,"
                    + "kind VARCHAR(16) NOT NULL DEFAULT 'TRIAL',"
                    + "token VARCHAR(64),"
                    + "url VARCHAR(500),"
                    + "title VARCHAR(120),"
                    + "trigger_reason VARCHAR(200),"
                    + "intent_score INT,"
                    + "status VARCHAR(16) NOT NULL DEFAULT 'SENT',"
                    + "sent_at DATETIME,"
                    + "clicked_at DATETIME,"
                    + "booked_at DATETIME,"
                    + "trial_id BIGINT,"
                    + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                    + "KEY idx_ai_link_user (org_id, external_user_id, sent_at),"
                    + "KEY idx_ai_link_token (token),"
                    + "KEY idx_ai_link_org_day (org_id, sent_at)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        } catch (Exception e) {
            log.debug("wecom_ai_link create skipped: {}", e.getMessage());
        }
    }

    private void alter(String sql, String label) {
        try {
            jdbcTemplate.execute(sql);
            log.info("wecom ai shop schema: {} added", label);
        } catch (Exception e) {
            // 字段已存在时忽略，保证重复启动幂等
            log.debug("wecom ai shop schema skip {}: {}", label, e.getMessage());
        }
    }
}
