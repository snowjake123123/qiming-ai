package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 沉睡客户主动触达：策略、联系人授权、活动、发送尝试、短链与统一事件表（H2 / MySQL 通用，幂等）
 */
@Slf4j
@Component
@Order(86)
@RequiredArgsConstructor
public class OutreachSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        createConfig();
        createStrategy();
        createContact();
        createCampaign();
        createAttempt();
        createLink();
        createEvent();
        index("CREATE INDEX IF NOT EXISTS idx_outreach_attempt_campaign ON mkt_outreach_attempt (org_id, campaign_id)");
        index("CREATE INDEX IF NOT EXISTS idx_outreach_attempt_lead ON mkt_outreach_attempt (org_id, lead_id)");
        index("CREATE INDEX IF NOT EXISTS idx_outreach_attempt_status ON mkt_outreach_attempt (org_id, status)");
        index("CREATE INDEX IF NOT EXISTS idx_outreach_event_campaign ON mkt_outreach_event (org_id, campaign_id)");
        index("CREATE INDEX IF NOT EXISTS idx_outreach_event_attempt ON mkt_outreach_event (org_id, attempt_id)");
        log.info("outreach schema ready: config / strategy / contact / campaign / attempt / link / event");
    }

    private void createConfig() {
        exec("CREATE TABLE IF NOT EXISTS mkt_outreach_config ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "enabled TINYINT DEFAULT 1,"
                + "time_window_start VARCHAR(5) DEFAULT '09:00',"
                + "time_window_end VARCHAR(5) DEFAULT '20:00',"
                + "require_consent TINYINT DEFAULT 0,"
                + "sms_cost DECIMAL(10,2) DEFAULT 0,"
                + "wecom_cost DECIMAL(10,2) DEFAULT 0,"
                + "created_at DATETIME,"
                + "updated_at DATETIME,"
                + "CONSTRAINT uk_outreach_config_org UNIQUE (org_id))");
    }

    private void createStrategy() {
        exec("CREATE TABLE IF NOT EXISTS mkt_outreach_strategy ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "tier VARCHAR(1) NOT NULL,"
                + "enabled TINYINT DEFAULT 1,"
                + "channels VARCHAR(32) DEFAULT 'WECOM,SMS',"
                + "max_attempts INT DEFAULT 3,"
                + "min_interval_hours INT DEFAULT 48,"
                + "daily_limit INT DEFAULT 1,"
                + "created_at DATETIME,"
                + "updated_at DATETIME,"
                + "CONSTRAINT uk_outreach_strategy_tier UNIQUE (org_id, tier))");
    }

    private void createContact() {
        exec("CREATE TABLE IF NOT EXISTS mkt_outreach_contact ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "subject_type VARCHAR(24) DEFAULT 'CRM_LEAD',"
                + "subject_id BIGINT NOT NULL,"
                + "lead_id BIGINT,"
                + "name VARCHAR(80),"
                + "phone VARCHAR(32),"
                + "external_user_id VARCHAR(80),"
                + "tier VARCHAR(1),"
                + "concerns VARCHAR(200),"
                + "consent_status VARCHAR(16) DEFAULT 'UNKNOWN',"
                + "consent_source VARCHAR(32),"
                + "opt_out TINYINT DEFAULT 0,"
                + "blacklist TINYINT DEFAULT 0,"
                + "blacklist_reason VARCHAR(200),"
                + "last_contact_at DATETIME,"
                + "created_at DATETIME,"
                + "updated_at DATETIME,"
                + "CONSTRAINT uk_outreach_contact_subject UNIQUE (org_id, subject_type, subject_id))");
    }

    private void createCampaign() {
        exec("CREATE TABLE IF NOT EXISTS mkt_outreach_campaign ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "name VARCHAR(120),"
                + "tier_filter VARCHAR(8),"
                + "status VARCHAR(16) DEFAULT 'RUNNING',"
                + "total_count INT DEFAULT 0,"
                + "sent_count INT DEFAULT 0,"
                + "failed_count INT DEFAULT 0,"
                + "pending_count INT DEFAULT 0,"
                + "click_count INT DEFAULT 0,"
                + "reply_count INT DEFAULT 0,"
                + "intent_count INT DEFAULT 0,"
                + "invite_count INT DEFAULT 0,"
                + "deal_count INT DEFAULT 0,"
                + "skipped_count INT DEFAULT 0,"
                + "cost DECIMAL(12,2) DEFAULT 0,"
                + "created_by BIGINT,"
                + "created_at DATETIME,"
                + "updated_at DATETIME)");
    }

    private void createAttempt() {
        exec("CREATE TABLE IF NOT EXISTS mkt_outreach_attempt ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "campaign_id BIGINT NOT NULL,"
                + "contact_id BIGINT,"
                + "lead_id BIGINT,"
                + "tier VARCHAR(1),"
                + "concerns VARCHAR(200),"
                + "channel VARCHAR(16),"
                + "status VARCHAR(24),"
                + "content TEXT,"
                + "link_code VARCHAR(32),"
                + "external_task_id BIGINT,"
                + "provider_msg_id VARCHAR(80),"
                + "cost DECIMAL(10,2) DEFAULT 0,"
                + "fail_reason VARCHAR(300),"
                + "scheduled_at DATETIME,"
                + "sent_at DATETIME,"
                + "replied_at DATETIME,"
                + "created_at DATETIME,"
                + "updated_at DATETIME)");
    }

    private void createLink() {
        exec("CREATE TABLE IF NOT EXISTS mkt_outreach_link ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "code VARCHAR(32) NOT NULL,"
                + "campaign_id BIGINT,"
                + "attempt_id BIGINT,"
                + "lead_id BIGINT,"
                + "contact_id BIGINT,"
                + "expires_at DATETIME,"
                + "click_count INT DEFAULT 0,"
                + "last_click_at DATETIME,"
                + "created_at DATETIME,"
                + "CONSTRAINT uk_outreach_link_code UNIQUE (code))");
    }

    private void createEvent() {
        exec("CREATE TABLE IF NOT EXISTS mkt_outreach_event ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "subject_type VARCHAR(24) DEFAULT 'CRM_LEAD',"
                + "subject_id BIGINT,"
                + "lead_id BIGINT,"
                + "campaign_id BIGINT,"
                + "attempt_id BIGINT,"
                + "channel VARCHAR(16),"
                + "event_type VARCHAR(32) NOT NULL,"
                + "amount DECIMAL(12,2) DEFAULT 0,"
                + "note VARCHAR(300),"
                + "payload TEXT,"
                + "occurred_at DATETIME,"
                + "created_at DATETIME)");
    }

    private void index(String sql) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception e) {
            log.debug("outreach index skipped: {}", e.getMessage());
        }
    }

    private void exec(String sql) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception e) {
            log.warn("outreach schema create failed: {}", e.getMessage());
        }
    }
}
