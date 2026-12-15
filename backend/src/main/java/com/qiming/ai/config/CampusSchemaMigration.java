package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 多校区：校区表 + 各业务表 campus_id，历史数据回填到机构默认校区（机构没有校区时自动建「总部」）
 */
@Slf4j
@Component
@Order(11)
@RequiredArgsConstructor
public class CampusSchemaMigration implements ApplicationRunner {

    /** 加 campus_id 列的业务表：学员、班级、线索、订单、课次、员工 */
    private static final List<String> COLUMN_TABLES = List.of(
            "edu_student", "edu_class", "crm_lead", "edu_order", "edu_lesson", "sys_user");

    /** 按机构默认校区兜底的表；课次不在这里，它必须跟随班级校区 */
    private static final List<String> CAMPUS_TABLES = List.of(
            "edu_student", "edu_class", "crm_lead", "edu_order", "sys_user");

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        createTable("CREATE TABLE IF NOT EXISTS sys_campus ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "name VARCHAR(60) NOT NULL,"
                + "address VARCHAR(200),"
                + "phone VARCHAR(30),"
                + "principal_id BIGINT,"
                + "status VARCHAR(16) DEFAULT 'ACTIVE',"
                + "sort_no INT DEFAULT 0,"
                + "created_at DATETIME)");
        createIndex("CREATE INDEX idx_campus_org ON sys_campus (org_id, status)");
        for (String table : COLUMN_TABLES) {
            addColumn(table, "campus_id", "BIGINT");
        }
        createIndex("CREATE INDEX idx_student_campus ON edu_student (org_id, campus_id)");
        createIndex("CREATE INDEX idx_class_campus ON edu_class (org_id, campus_id)");
        createIndex("CREATE INDEX idx_lead_campus ON crm_lead (org_id, campus_id)");
        createIndex("CREATE INDEX idx_order_campus ON edu_order (org_id, campus_id)");
        backfillCampus();
        log.info("campus schema ready");
    }

    /**
     * 老数据没有校区：统一落到机构的第一个校区，保证按校区过滤后依然能看到全部历史学员
     */
    public void backfillCampus() {
        List<Long> orgIds;
        try {
            orgIds = jdbcTemplate.queryForList("SELECT id FROM sys_org", Long.class);
        } catch (Exception e) {
            log.warn("campus backfill skipped: {}", e.getMessage());
            return;
        }
        for (Long orgId : orgIds) {
            Long campusId = ensureDefaultCampus(orgId);
            if (campusId == null) {
                continue;
            }
            for (String table : CAMPUS_TABLES) {
                try {
                    jdbcTemplate.update("UPDATE " + table
                            + " SET campus_id = ? WHERE org_id = ? AND campus_id IS NULL", campusId, orgId);
                } catch (Exception e) {
                    log.debug("campus backfill {}.{} skipped: {}", table, orgId, e.getMessage());
                }
            }
        }
        // 已排的课次必须跟随班级校区：归到默认校区会让「生成上课提醒」「课表」在其他校区都查不到
        try {
            jdbcTemplate.update("UPDATE edu_lesson SET campus_id ="
                    + " (SELECT c.campus_id FROM edu_class c WHERE c.id = edu_lesson.class_id)"
                    + " WHERE class_id IS NOT NULL");
        } catch (Exception e) {
            log.debug("lesson campus backfill skipped: {}", e.getMessage());
        }
        // 班级也没分校区时，课次再落回机构默认校区
        for (Long orgId : orgIds) {
            Long campusId = ensureDefaultCampus(orgId);
            if (campusId == null) {
                continue;
            }
            try {
                jdbcTemplate.update("UPDATE edu_lesson SET campus_id = ?"
                        + " WHERE org_id = ? AND campus_id IS NULL", campusId, orgId);
            } catch (Exception e) {
                log.debug("lesson campus fallback skipped: {}", e.getMessage());
            }
        }
    }

    private Long ensureDefaultCampus(Long orgId) {
        Long existing = firstCampus(orgId);
        if (existing != null) {
            return existing;
        }
        try {
            jdbcTemplate.update("INSERT INTO sys_campus (org_id, name, status, sort_no, created_at)"
                    + " VALUES (?, ?, ?, ?, ?)", orgId, "总部", "ACTIVE", 1, LocalDateTime.now());
        } catch (Exception e) {
            log.warn("campus default create failed: {}", e.getMessage());
            return null;
        }
        return firstCampus(orgId);
    }

    private Long firstCampus(Long orgId) {
        try {
            List<Long> ids = jdbcTemplate.queryForList(
                    "SELECT id FROM sys_campus WHERE org_id = ? ORDER BY sort_no ASC, id ASC", Long.class, orgId);
            return ids.isEmpty() ? null : ids.get(0);
        } catch (Exception e) {
            log.debug("campus query skipped: {}", e.getMessage());
            return null;
        }
    }

    private void createTable(String ddl) {
        try {
            jdbcTemplate.execute(ddl);
        } catch (Exception e) {
            log.warn("campus schema create failed: {}", e.getMessage());
        }
    }

    private void addColumn(String table, String column, String type) {
        try {
            jdbcTemplate.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + type);
        } catch (Exception e) {
            log.debug("campus column {}.{} skipped: {}", table, column, e.getMessage());
        }
    }

    private void createIndex(String ddl) {
        try {
            jdbcTemplate.execute(ddl);
        } catch (Exception e) {
            log.debug("campus index skipped: {}", e.getMessage());
        }
    }
}
