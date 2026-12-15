package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 学员档案与企微客户绑定：edu_student.wecom_external_user_id
 */
@Slf4j
@Component
@Order(14)
@RequiredArgsConstructor
public class StudentWecomSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute("ALTER TABLE edu_student ADD COLUMN wecom_external_user_id VARCHAR(120)");
        } catch (Exception e) {
            log.debug("student wecom column skipped: {}", e.getMessage());
        }
        try {
            jdbcTemplate.execute("CREATE INDEX idx_student_wecom ON edu_student (org_id, wecom_external_user_id)");
        } catch (Exception e) {
            log.debug("student wecom index skipped: {}", e.getMessage());
        }
        log.info("student wecom schema ready");
    }
}
