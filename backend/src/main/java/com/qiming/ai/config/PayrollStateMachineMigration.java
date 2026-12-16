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
     * 唯一索引幂等创建：已存在只打 INFO；真正因重复数据建不上才 WARN 并给出排查 SQL。
     * MySQL 的索引入口是 information_schema.statistics，H2 是 information_schema.indexes，两套都试。
     */
    private void ensureUniqueIndex(String name, String table, String columns) {
        String source = indexSource(name, table);
        if (source != null) {
            log.info("unique index {} already exists ({})", name, source);
            return;
        }
        try {
            jdbcTemplate.execute("CREATE UNIQUE INDEX " + name + " ON " + table + " " + columns);
            log.info("unique index {} created", name);
        } catch (Exception e) {
            if (alreadyExists(e)) {
                // 并发 / 连接池慢半拍：索引其实已建好，按 INFO 处理，不误导成重复数据
                log.info("unique index {} already exists（create 返回已存在）", name);
                return;
            }
            log.warn("unique index {} 创建失败，通常是存在重复版本数据；请先执行 "
                    + "SELECT org_id, teacher_id, `month`, lesson_type, version, COUNT(*) FROM " + table
                    + " GROUP BY org_id, teacher_id, `month`, lesson_type, version HAVING COUNT(*) > 1 "
                    + "清理后再重启：{}", name, e.getMessage());
        }
    }

    /**
     * 两个元数据视图依次探测，返回命中的来源名；都查不到返回 null
     */
    private String indexSource(String name, String table) {
        String[][] probes = {
                {"statistics", "SELECT COUNT(*) FROM information_schema.statistics "
                        + "WHERE index_name = ? AND table_name = ?"},
                {"indexes", "SELECT COUNT(*) FROM information_schema.indexes "
                        + "WHERE index_name = ? AND table_name = ?"}};
        for (String[] probe : probes) {
            try {
                Integer exists = jdbcTemplate.queryForObject(probe[1], Integer.class, name, table);
                if (exists != null && exists > 0) {
                    return probe[0];
                }
                // 视图可用但没有该索引：可直接判定不存在，继续查下一个视图意义不大
                return null;
            } catch (Exception e) {
                log.debug("index probe {} unavailable: {}", probe[0], e.getMessage());
            }
        }
        return null;
    }

    private boolean alreadyExists(Exception e) {
        String message = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
        return message.contains("already exists") || message.contains("1061") || message.contains("duplicate");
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
