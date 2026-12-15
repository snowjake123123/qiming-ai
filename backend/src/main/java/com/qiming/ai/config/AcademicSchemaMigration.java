package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 教务经营闭环（课时流水 / 收费订单 / 请假申请）增量结构迁移：H2 / MySQL 通用，幂等
 */
@Slf4j
@Component
@Order(3)
@RequiredArgsConstructor
public class AcademicSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        createQuietly("CREATE TABLE IF NOT EXISTS edu_lesson_hour_log ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "student_id BIGINT NOT NULL,"
                + "lesson_id BIGINT,"
                + "type VARCHAR(16) NOT NULL,"
                + "hours INT NOT NULL,"
                + "balance_after INT DEFAULT 0,"
                + "remark VARCHAR(200),"
                + "operator_id BIGINT,"
                + "created_at DATETIME)");
        createQuietly("CREATE TABLE IF NOT EXISTS edu_order ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "order_no VARCHAR(32) NOT NULL,"
                + "student_id BIGINT NOT NULL,"
                + "course_id BIGINT,"
                + "course_name VARCHAR(64),"
                + "type VARCHAR(16) NOT NULL,"
                + "lessons INT DEFAULT 0,"
                + "amount DECIMAL(10,2) DEFAULT 0,"
                + "discount DECIMAL(10,2) DEFAULT 0,"
                + "paid DECIMAL(10,2) DEFAULT 0,"
                + "pay_method VARCHAR(16),"
                + "status VARCHAR(16) DEFAULT 'UNPAID',"
                + "sales_id BIGINT,"
                + "remark VARCHAR(200),"
                + "paid_at DATETIME,"
                + "created_at DATETIME)");
        createQuietly("CREATE TABLE IF NOT EXISTS edu_leave_request ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "student_id BIGINT NOT NULL,"
                + "lesson_id BIGINT,"
                + "leave_date DATE NOT NULL,"
                + "reason VARCHAR(200),"
                + "status VARCHAR(16) DEFAULT 'PENDING',"
                + "apply_by VARCHAR(16) DEFAULT 'STAFF',"
                + "reviewer_id BIGINT,"
                + "reviewed_at DATETIME,"
                + "created_at DATETIME)");
        // P2：教室、提醒中心、多课包、试听转化
        createQuietly("CREATE TABLE IF NOT EXISTS edu_classroom ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "name VARCHAR(32) NOT NULL,"
                + "capacity INT DEFAULT 0,"
                + "location VARCHAR(64),"
                + "status VARCHAR(16) DEFAULT 'ACTIVE',"
                + "created_at DATETIME)");
        createQuietly("CREATE TABLE IF NOT EXISTS edu_notice ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "type VARCHAR(24) NOT NULL,"
                + "student_id BIGINT,"
                + "lesson_id BIGINT,"
                + "room_id BIGINT,"
                + "title VARCHAR(120),"
                + "content VARCHAR(800),"
                + "channel VARCHAR(16) DEFAULT 'INAPP',"
                + "status VARCHAR(16) DEFAULT 'PENDING',"
                + "sent_at DATETIME,"
                + "created_at DATETIME)");
        createQuietly("CREATE TABLE IF NOT EXISTS edu_hour_package ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "student_id BIGINT NOT NULL,"
                + "course_id BIGINT,"
                + "name VARCHAR(64),"
                + "total_hours INT DEFAULT 0,"
                + "used_hours INT DEFAULT 0,"
                + "expire_date DATE,"
                + "status VARCHAR(16) DEFAULT 'ACTIVE',"
                + "order_id BIGINT,"
                + "remark VARCHAR(200),"
                + "created_at DATETIME)");
        createQuietly("CREATE TABLE IF NOT EXISTS edu_trial ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "lead_id BIGINT,"
                + "child_name VARCHAR(32),"
                + "phone VARCHAR(32),"
                + "course_id BIGINT,"
                + "course_name VARCHAR(64),"
                + "teacher_id BIGINT,"
                + "room_id BIGINT,"
                + "trial_date DATE,"
                + "start_time VARCHAR(8),"
                + "end_time VARCHAR(8),"
                + "status VARCHAR(16) DEFAULT 'BOOKED',"
                + "feedback VARCHAR(500),"
                + "student_id BIGINT,"
                + "created_at DATETIME)");

        // 多学科适配：机构品类 / 课程学科 / 教室 / 迟到分钟 / 课包流水 / 图片打卡
        addColumnQuietly("sys_org", "category VARCHAR(24) DEFAULT 'ENGLISH'");
        addColumnQuietly("edu_course", "subject VARCHAR(24)");
        addColumnQuietly("edu_class", "room_id BIGINT");
        addColumnQuietly("edu_lesson", "room_id BIGINT");
        addColumnQuietly("edu_attendance", "late_minutes INT");
        addColumnQuietly("edu_lesson_hour_log", "package_id BIGINT");
        addColumnQuietly("edu_checkin", "image_key VARCHAR(255)");
        // 历史流水矫正：报名 / 续费 / 零售订单此前统一写成了 GRANT（赠课）
        backfillHourLogTypes();
        // 历史备注矫正：已收清的试听转化单不再保留「未收款，请补录」
        try {
            int fixed = jdbcTemplate.update("UPDATE edu_order SET remark = '试听转化自动生成，已收清' "
                    + "WHERE status = 'PAID' AND remark LIKE '%未收款%' AND remark LIKE '%请补录%'");
            if (fixed > 0) {
                log.info("paid order remark fixed: {}", fixed);
            }
        } catch (Exception e) {
            log.warn("paid order remark backfill skipped: {}", e.getMessage());
        }
        // 历史失效待办清理：原班级已删除的提示不再暴露内部编号；已重新分班的学员关闭待分班待办
        try {
            jdbcTemplate.update("UPDATE sys_todo SET content = '学员原班级已被删除，请重新分班' "
                    + "WHERE type = 'MANUAL' AND title LIKE '待分班：%' AND content LIKE '%原班级（编号%'");
            int closed = jdbcTemplate.update("UPDATE sys_todo SET status = 'DONE', done_at = CURRENT_TIMESTAMP "
                    + "WHERE type = 'MANUAL' AND status = 'PENDING' AND ref_type = 'STUDENT' AND title LIKE '待分班：%' "
                    + "AND ref_id IN (SELECT id FROM edu_student WHERE class_id IS NOT NULL)");
            if (closed > 0) {
                log.info("stale pending-class todos closed: {}", closed);
            }
        } catch (Exception e) {
            log.warn("stale todo backfill skipped: {}", e.getMessage());
        }
        log.info("academic schema ready");
    }

    /**
     * 历史课时流水类型矫正：按备注里的订单号回查订单类型，0 元订单保留赠课
     */
    private void backfillHourLogTypes() {
        List<Map<String, Object>> logs;
        try {
            logs = jdbcTemplate.queryForList(
                    "SELECT id, remark FROM edu_lesson_hour_log WHERE type = 'GRANT' AND remark LIKE '订单 %'");
        } catch (Exception e) {
            log.warn("hour log backfill skipped: {}", e.getMessage());
            return;
        }
        int fixed = 0;
        for (Map<String, Object> row : logs) {
            String remark = String.valueOf(row.get("remark"));
            int start = remark.indexOf("订单 ") + 3;
            if (start <= 2) {
                continue;
            }
            // 旧版备注有「订单 QMxxx 报名 96 课时」「订单 QMxxx 收款 96 课时」两种，统一按订单号解析
            int end = remark.indexOf(' ', start);
            String orderNo = (end > start ? remark.substring(start, end) : remark.substring(start)).trim();
            if (orderNo.isEmpty()) {
                continue;
            }
            List<String> types = jdbcTemplate.queryForList(
                    "SELECT type FROM edu_order WHERE order_no = ? AND (COALESCE(amount, 0) - COALESCE(discount, 0)) > 0",
                    String.class, orderNo);
            if (types.isEmpty()) {
                continue;
            }
            String orderType = types.get(0);
            String logType = "RENEW".equals(orderType) || "RETAIL".equals(orderType) ? orderType : "ENROLL";
            fixed += jdbcTemplate.update(
                    "UPDATE edu_lesson_hour_log SET type = ? WHERE id = ? AND type = 'GRANT'", logType, row.get("id"));
        }
        if (fixed > 0) {
            log.info("hour log type backfilled: {}", fixed);
        }
    }

    private void createQuietly(String ddl) {
        try {
            jdbcTemplate.execute(ddl);
        } catch (Exception e) {
            log.warn("academic schema migration create failed: {}", e.getMessage());
        }
    }

    private void addColumnQuietly(String table, String definition) {
        try {
            jdbcTemplate.execute("ALTER TABLE " + table + " ADD COLUMN " + definition);
        } catch (Exception e) {
            // 列已存在时重复执行会报错，这里静默跳过，保证幂等
            log.debug("column exists: {} {}", table, definition);
        }
    }
}
