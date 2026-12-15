package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * P5 教务闭环：请假转补课单、欠课时台账、学员异动、课包过期处理
 */
@Slf4j
@Component
@Order(36)
@RequiredArgsConstructor
public class P5MakeupSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS edu_makeup_lesson ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "student_id BIGINT NOT NULL,"
                    + "class_id BIGINT,"
                    + "leave_id BIGINT,"
                    + "lesson_id BIGINT,"
                    + "course_id BIGINT,"
                    + "title VARCHAR(200),"
                    + "makeup_date DATE,"
                    + "start_time VARCHAR(8),"
                    + "end_time VARCHAR(8),"
                    + "teacher_id BIGINT,"
                    + "room_id BIGINT,"
                    + "status VARCHAR(20) DEFAULT 'PENDING',"
                    + "remark VARCHAR(500),"
                    + "created_by BIGINT,"
                    + "created_at DATETIME,"
                    + "done_at DATETIME)");
        } catch (Exception e) {
            log.warn("p5 makeup table create failed: {}", e.getMessage());
        }
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS edu_student_change ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "student_id BIGINT NOT NULL,"
                    + "type VARCHAR(20) NOT NULL,"
                    + "from_class_id BIGINT,"
                    + "to_class_id BIGINT,"
                    + "effective_date DATE,"
                    + "reason VARCHAR(500),"
                    + "status VARCHAR(20) DEFAULT 'PENDING',"
                    + "applicant_id BIGINT,"
                    + "reviewer_id BIGINT,"
                    + "reviewed_at DATETIME,"
                    + "review_remark VARCHAR(500),"
                    + "created_at DATETIME)");
        } catch (Exception e) {
            log.warn("p5 student change table create failed: {}", e.getMessage());
        }
        try {
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_makeup_org "
                    + "ON edu_makeup_lesson (org_id, status)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_makeup_student "
                    + "ON edu_makeup_lesson (org_id, student_id)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_makeup_leave "
                    + "ON edu_makeup_lesson (org_id, leave_id)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_student_change_org "
                    + "ON edu_student_change (org_id, status)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_student_change_student "
                    + "ON edu_student_change (org_id, student_id)");
        } catch (Exception e) {
            log.debug("p5 index skipped: {}", e.getMessage());
        }
        // 欠课时台账：可用课时不足时先扣到 0，差额记在这里，续费发课时时抵扣
        addColumn("edu_student", "owed_lessons INT DEFAULT 0");
        // 课包到期提醒只看一次，避免每天重复给家长发消息
        addColumn("edu_hour_package", "expire_notified INT DEFAULT 0");
        log.info("p5 makeup & student change schema ready");
    }

    /**
     * H2 支持 ADD COLUMN IF NOT EXISTS，MySQL 不支持，退回普通写法靠报错保证幂等
     */
    private void addColumn(String table, String definition) {
        try {
            jdbcTemplate.execute("ALTER TABLE " + table + " ADD COLUMN IF NOT EXISTS " + definition);
        } catch (Exception e) {
            try {
                jdbcTemplate.execute("ALTER TABLE " + table + " ADD COLUMN " + definition);
            } catch (Exception ignored) {
                log.debug("p5 column exists: {} {}", table, definition);
            }
        }
    }
}
