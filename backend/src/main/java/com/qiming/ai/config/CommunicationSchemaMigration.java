package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 线索沟通记录：把企微聊天记录沉淀为线索跟进记录，支持手动补录与 AI 回复留痕
 */
@Slf4j
@Component
@Order(8)
@RequiredArgsConstructor
public class CommunicationSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        createTable("CREATE TABLE IF NOT EXISTS crm_communication ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "lead_id BIGINT NOT NULL,"
                + "channel VARCHAR(24) DEFAULT 'WECOM',"
                + "direction VARCHAR(8) DEFAULT 'NOTE',"
                + "source VARCHAR(24) DEFAULT 'MANUAL',"
                + "msg_type VARCHAR(16),"
                + "content TEXT,"
                + "external_user_id VARCHAR(80),"
                + "open_kf_id VARCHAR(80),"
                + "msg_id VARCHAR(80),"
                + "sender_name VARCHAR(80),"
                + "created_by BIGINT,"
                + "happened_at DATETIME,"
                + "created_at DATETIME)");
        createIndex("CREATE UNIQUE INDEX uk_comm_msg ON crm_communication (org_id, msg_id)");
        createIndex("CREATE INDEX idx_comm_lead ON crm_communication (lead_id, happened_at)");
        try {
            jdbcTemplate.execute("ALTER TABLE crm_communication ADD COLUMN student_id BIGINT");
        } catch (Exception e) {
            log.debug("communication student_id column skipped: {}", e.getMessage());
        }
        createIndex("CREATE INDEX idx_comm_student ON crm_communication (student_id, happened_at)");
        log.info("communication schema ready");
    }

    private void createTable(String ddl) {
        try {
            jdbcTemplate.execute(ddl);
        } catch (Exception e) {
            log.warn("communication schema create failed: {}", e.getMessage());
        }
    }

    private void createIndex(String ddl) {
        try {
            jdbcTemplate.execute(ddl);
        } catch (Exception e) {
            log.debug("communication index skipped: {}", e.getMessage());
        }
    }
}
