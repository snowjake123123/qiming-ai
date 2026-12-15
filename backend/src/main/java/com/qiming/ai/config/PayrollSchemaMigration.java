package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * P1-11 教师课酬与工资结算：按月存放每位老师的课酬计算结果，校长复核确认后结算
 */
@Slf4j
@Component
@Order(47)
@RequiredArgsConstructor
public class PayrollSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        // month 是 H2 保留字，列名统一用反引号包住，MySQL 同样兼容
        alter("CREATE TABLE IF NOT EXISTS edu_teacher_payroll ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "teacher_id BIGINT NOT NULL,"
                + "`month` VARCHAR(7) NOT NULL,"
                + "rule_type VARCHAR(20),"
                + "unit_price DECIMAL(12,2),"
                + "lesson_count INT DEFAULT 0,"
                + "consumed_count INT DEFAULT 0,"
                + "attendance_count INT DEFAULT 0,"
                + "amount DECIMAL(12,2) DEFAULT 0,"
                + "status VARCHAR(20) DEFAULT 'DRAFT',"
                + "remark VARCHAR(500),"
                + "updated_by BIGINT,"
                + "created_at DATETIME,"
                + "updated_at DATETIME)");
        // 同一老师同一月只允许一条记录，重复生成走更新
        alter("CREATE UNIQUE INDEX IF NOT EXISTS uk_payroll_teacher_month "
                + "ON edu_teacher_payroll (org_id, teacher_id, `month`)");
        alter("CREATE INDEX IF NOT EXISTS idx_payroll_month ON edu_teacher_payroll (org_id, `month`)");
        log.info("payroll schema ready");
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
                log.debug("payroll alter skipped: {}", ignored.getMessage());
            }
        }
    }
}
