package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 语音识别相关字段：打卡转写文本与本次跟读的参考内容
 */
@Slf4j
@Component
@Order(6)
@RequiredArgsConstructor
public class VoiceSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        addColumn("edu_checkin", "transcript", "TEXT");
        addColumn("edu_checkin", "expected_text", "TEXT");
        addColumn("edu_checkin", "asr_status", "VARCHAR(24)");
        log.info("voice schema ready");
    }

    private void addColumn(String table, String column, String type) {
        try {
            jdbcTemplate.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + type);
        } catch (Exception ignore) {
            // 已存在则跳过
        }
    }
}
