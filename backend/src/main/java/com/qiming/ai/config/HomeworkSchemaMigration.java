package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 作业拍照提交与批改：新增 edu_homework 表
 */
@Slf4j
@Component
@Order(21)
@RequiredArgsConstructor
public class HomeworkSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS edu_homework ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "campus_id BIGINT,"
                    + "class_id BIGINT,"
                    + "lesson_id BIGINT,"
                    + "student_id BIGINT NOT NULL,"
                    + "teacher_id BIGINT,"
                    + "subject VARCHAR(40),"
                    + "title VARCHAR(160),"
                    + "requirement VARCHAR(500),"
                    + "images_json TEXT,"
                    + "note VARCHAR(500),"
                    + "status VARCHAR(16) DEFAULT 'SUBMITTED',"
                    + "ai_score INT,"
                    + "ai_level VARCHAR(32),"
                    + "ai_comment TEXT,"
                    + "ai_detail_json TEXT,"
                    + "ai_source VARCHAR(16),"
                    + "ai_at DATETIME,"
                    + "comment_status VARCHAR(20) DEFAULT 'PENDING',"
                    + "score INT,"
                    + "teacher_comment TEXT,"
                    + "reviewer_id BIGINT,"
                    + "reviewed_at DATETIME,"
                    + "created_by BIGINT,"
                    + "created_at DATETIME)");
            log.info("homework schema ready");
        } catch (Exception e) {
            log.warn("homework schema create failed: {}", e.getMessage());
        }
        try {
            // 已有表补列：标记 AI 判定为「疑似非本学科」的作业，等老师人工复核
            jdbcTemplate.execute("ALTER TABLE edu_homework ADD COLUMN comment_status VARCHAR(20) DEFAULT 'PENDING'");
        } catch (Exception e) {
            log.debug("homework comment_status column skipped: {}", e.getMessage());
        }
    }
}
