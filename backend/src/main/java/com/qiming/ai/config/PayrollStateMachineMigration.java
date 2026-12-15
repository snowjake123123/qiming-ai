package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 教师课酬状态机与版本化：
 * DRAFT → PENDING_REVIEW → CONFIRMED → PAID，另有 VOID / SUPERSEDED。
 * 同一老师同一月允许保留多版本，旧版置 SUPERSEDED，因此原「老师 + 月」唯一索引必须移除。
 * 班级课与 1对1 分行计价，新增 lesson_type 字段。
 */
@Slf4j
@Component
@Order(63)
@RequiredArgsConstructor
public class PayrollStateMachineMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        addColumn("lesson_type", "VARCHAR(20) DEFAULT 'CLASS'");
        addColumn("version", "INT DEFAULT 1");
        addColumn("parent_id", "BIGINT");
        addColumn("superseded_by_id", "BIGINT");
        addColumn("reversal_of_id", "BIGINT");
        addColumn("source_month", "VARCHAR(7)");
        addColumn("supplement", "TINYINT DEFAULT 0");
        addColumn("confirmed_at", "DATETIME");
        addColumn("paid_at", "DATETIME");
        dropUniqueTeacherMonth();
        try {
            jdbcTemplate.execute("UPDATE edu_teacher_payroll SET lesson_type = 'CLASS' WHERE lesson_type IS NULL");
        } catch (Exception e) {
            log.debug("payroll lesson type backfill skipped: {}", e.getMessage());
        }
        try {
            jdbcTemplate.execute("CREATE INDEX idx_payroll_teacher_month_type "
                    + "ON edu_teacher_payroll (org_id, teacher_id, `month`, lesson_type, version)");
        } catch (Exception e) {
            log.debug("payroll composite index exists");
        }
        // 幂等键：同一老师 + 月 + 课型的版本号唯一，生成 / 补发都不会写出两条同号记录
        ensureUniqueIndex("uk_payroll_version", "edu_teacher_payroll",
                "(org_id, teacher_id, `month`, lesson_type, version)");
    }

    /**
     * 唯一索引幂等创建：已存在直接跳过（不刷告警），创建失败才提示清理重复数据
     */
    private void ensureUniqueIndex(String name, String table, String columns) {
        try {
            Integer exists = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.indexes WHERE index_name = ?",
                    Integer.class, name);
            if (exists != null && exists > 0) {
                log.info("unique index {} already exists", name);
                return;
            }
        } catch (Exception e) {
            log.debug("index existence check failed: {}", e.getMessage());
        }
        try {
            jdbcTemplate.execute("CREATE UNIQUE INDEX " + name + " ON " + table + " " + columns);
            log.info("unique index {} created", name);
        } catch (Exception e) {
            log.warn("unique index {} 创建失败，通常是存在重复版本数据；请先执行 "
                    + "SELECT org_id, teacher_id, `month`, lesson_type, version, COUNT(*) FROM " + table
                    + " GROUP BY org_id, teacher_id, `month`, lesson_type, version HAVING COUNT(*) > 1 "
                    + "清理后再重启：{}", name, e.getMessage());
        }
    }

    private void dropUniqueTeacherMonth() {
        for (String sql : new String[]{
                "ALTER TABLE edu_teacher_payroll DROP INDEX uk_payroll_teacher_month",
                "DROP INDEX uk_payroll_teacher_month ON edu_teacher_payroll"}) {
            try {
                jdbcTemplate.execute(sql);
                return;
            } catch (Exception ignored) {
                // 索引不存在或数据库语法不同，继续尝试下一种
            }
        }
    }

    private void addColumn(String column, String type) {
        try {
            jdbcTemplate.execute("ALTER TABLE edu_teacher_payroll ADD COLUMN " + column + " " + type);
        } catch (Exception e) {
            // 列已存在
        }
    }
}
