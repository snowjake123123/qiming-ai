package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 企微 AI 接待增强：客服策略 JSON + 会话客户记忆
 */
@Slf4j
@Component
@Order(22)
@RequiredArgsConstructor
public class WecomAiSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        alter("ALTER TABLE wecom_kf ADD COLUMN ai_config_json TEXT");
        alter("ALTER TABLE wecom_conversation ADD COLUMN ai_summary TEXT");
        alter("ALTER TABLE wecom_conversation ADD COLUMN ai_tags VARCHAR(300)");
        alter("ALTER TABLE wecom_conversation ADD COLUMN ai_stage VARCHAR(40)");
        alter("ALTER TABLE wecom_conversation ADD COLUMN ai_next_action VARCHAR(300)");
        alter("ALTER TABLE wecom_conversation ADD COLUMN ai_memory_at DATETIME");
        log.info("wecom ai schema ready");
    }

    private void alter(String sql) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception e) {
            // 字段已存在时忽略，保证重复启动幂等
            log.debug("wecom ai schema skipped: {}", e.getMessage());
        }
    }
}
