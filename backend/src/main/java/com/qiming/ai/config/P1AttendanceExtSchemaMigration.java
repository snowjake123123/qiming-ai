package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * P1-14 考勤方式扩展：点名照片、到校时间、签退时间。
 * 老库升级只加列，不改 schema.sql 既有建表语句，H2(MySQL 模式) 与 MySQL 均适用。
 */
@Slf4j
@Component
@Order(42)
@RequiredArgsConstructor
public class P1AttendanceExtSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        alter("ALTER TABLE edu_attendance ADD COLUMN photo_key VARCHAR(300)", "点名照片");
        alter("ALTER TABLE edu_attendance ADD COLUMN check_in_time DATETIME", "到校时间");
        alter("ALTER TABLE edu_attendance ADD COLUMN check_out_time DATETIME", "签退时间");
        log.info("attendance photo / check-in / check-out schema ready");
    }

    private void alter(String ddl, String label) {
        try {
            jdbcTemplate.execute(ddl);
        } catch (Exception e) {
            // 字段已存在时忽略，保证重复启动幂等
            log.debug("attendance {} column skipped: {}", label, e.getMessage());
        }
    }
}
