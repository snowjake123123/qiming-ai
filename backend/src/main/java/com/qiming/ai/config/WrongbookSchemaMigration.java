package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 错题本：课后测评与作业批改里的错题按学员沉淀，老师与家长可按知识点与错误次数复习
 */
@Slf4j
@Component
@Order(56)
@RequiredArgsConstructor
public class WrongbookSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        alter("CREATE TABLE IF NOT EXISTS edu_wrong_question ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "student_id BIGINT NOT NULL,"
                + "source_type VARCHAR(20) NOT NULL,"
                + "source_id BIGINT,"
                + "question VARCHAR(500),"
                + "correct_answer VARCHAR(500),"
                + "student_answer VARCHAR(500),"
                + "knowledge_point VARCHAR(120),"
                + "question_key VARCHAR(64) NOT NULL,"
                + "wrong_count INT DEFAULT 1,"
                + "last_wrong_at DATETIME,"
                + "mastered INT DEFAULT 0,"
                + "created_at DATETIME)");
        // 同一学员同一道题只有一条记录，重复出错走 wrong_count 累加
        alter("CREATE UNIQUE INDEX IF NOT EXISTS uk_wrong_question "
                + "ON edu_wrong_question (org_id, student_id, question_key)");
        alter("CREATE INDEX IF NOT EXISTS idx_wrong_student "
                + "ON edu_wrong_question (org_id, student_id, mastered)");
        // 幂等判重：同一份测评 / 作业只沉淀一次
        alter("CREATE INDEX IF NOT EXISTS idx_wrong_source "
                + "ON edu_wrong_question (org_id, source_type, source_id, student_id)");
        log.info("wrongbook schema ready");
    }

    /**
     * MySQL 不支持 CREATE INDEX IF NOT EXISTS，退回普通写法靠报错保证幂等
     */
    private void alter(String sql) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception e) {
            String fallback = sql.replace("CREATE INDEX IF NOT EXISTS", "CREATE INDEX")
                    .replace("CREATE UNIQUE INDEX IF NOT EXISTS", "CREATE UNIQUE INDEX");
            try {
                jdbcTemplate.execute(fallback);
            } catch (Exception ignored) {
                log.debug("wrongbook alter skipped: {}", ignored.getMessage());
            }
        }
    }
}
