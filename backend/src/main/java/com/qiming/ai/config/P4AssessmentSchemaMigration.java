package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * P4 课后动态测评：每节课后按班级生成测评任务，家长完成后回写成绩与续费支撑
 */
@Slf4j
@Component
@Order(35)
@RequiredArgsConstructor
public class P4AssessmentSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS edu_assessment_task ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "student_id BIGINT NOT NULL,"
                    + "class_id BIGINT,"
                    + "lesson_id BIGINT,"
                    + "quiz_id BIGINT,"
                    + "title VARCHAR(200),"
                    + "type VARCHAR(30),"
                    + "source VARCHAR(20),"
                    + "status VARCHAR(20),"
                    + "due_date DATE,"
                    + "score INT,"
                    + "checkin_id BIGINT,"
                    + "created_by BIGINT,"
                    + "created_at DATETIME,"
                    + "done_at DATETIME)");
        } catch (Exception e) {
            log.warn("p4 table create failed: {}", e.getMessage());
        }
        try {
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_assessment_org "
                    + "ON edu_assessment_task (org_id, status)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_assessment_student "
                    + "ON edu_assessment_task (org_id, student_id)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_assessment_lesson "
                    + "ON edu_assessment_task (org_id, lesson_id)");
        } catch (Exception e) {
            log.debug("p4 index skipped: {}", e.getMessage());
        }
        log.info("p4 assessment schema ready");
    }
}
