package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 家长自助绑定企微：记录家长绑定家长微信的时间，绑定关系仍复用 edu_student.wecom_external_user_id
 */
@Slf4j
@Component
@Order(16)
@RequiredArgsConstructor
public class ParentWecomBindSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            // H2/MySQL 均使用普通 ADD COLUMN；列已存在时由下方异常捕获保证幂等
            jdbcTemplate.execute("ALTER TABLE edu_student ADD COLUMN wecom_bound_at DATETIME");
        } catch (Exception e) {
            log.debug("student wecom bound time column skipped: {}", e.getMessage());
        }
        log.info("parent wecom bind schema ready");
    }
}
