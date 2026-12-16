package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 满意度问卷任课老师快照：生成时把课次任课老师姓名写入 edu_survey.teacher_name，
 * 避免只存 teacher_id 时因账号变更 / 历史回退到操作人导致老师显示错误。
 */
@Slf4j
@Component
@Order(66)
@RequiredArgsConstructor
public class SurveyTeacherSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute("ALTER TABLE edu_survey ADD COLUMN teacher_name VARCHAR(60)");
        } catch (Exception e) {
            log.debug("survey teacher_name column exists");
        }
        // 历史数据兜底：没有快照的按学员所在班级的任课老师回填姓名；
        // 仍取不到时留空，展示层统一显示「未指定」，不再回退到操作人
        try {
            int rows = jdbcTemplate.update("UPDATE edu_survey SET teacher_name = ("
                    + "SELECT u.name FROM sys_user u WHERE u.id = ("
                    + "SELECT c.teacher_id FROM edu_class c WHERE c.id = ("
                    + "SELECT st.class_id FROM edu_student st WHERE st.id = edu_survey.student_id))) "
                    + "WHERE teacher_name IS NULL");
            if (rows > 0) {
                log.info("survey teacher snapshot backfilled: {}", rows);
            }
        } catch (Exception e) {
            log.warn("survey teacher snapshot backfill skipped: {}", e.getMessage());
        }
    }
}
