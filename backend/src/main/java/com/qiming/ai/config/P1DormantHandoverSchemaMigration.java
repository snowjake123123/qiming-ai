package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * P1：沉睡客户识别与唤醒、离职交接
 * - crm_lead 上记录沉睡标记、唤醒时间与唤醒次数
 * - edu_student.owner_id：学员分管人（原系统没有这个字段，交接时按人切换）
 * - sys_user 记录交接去向
 * - 唤醒留痕与交接记录各一张表
 */
@Slf4j
@Component
@Order(32)
@RequiredArgsConstructor
public class P1DormantHandoverSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        alter("ALTER TABLE crm_lead ADD COLUMN dormant_flag INT DEFAULT 0", "crm_lead.dormant_flag");
        alter("ALTER TABLE crm_lead ADD COLUMN dormant_type VARCHAR(20)", "crm_lead.dormant_type");
        alter("ALTER TABLE crm_lead ADD COLUMN dormant_at DATETIME", "crm_lead.dormant_at");
        alter("ALTER TABLE crm_lead ADD COLUMN wake_at DATETIME", "crm_lead.wake_at");
        alter("ALTER TABLE crm_lead ADD COLUMN wake_count INT DEFAULT 0", "crm_lead.wake_count");
        alter("ALTER TABLE crm_lead ADD COLUMN wake_channel VARCHAR(60)", "crm_lead.wake_channel");
        alter("ALTER TABLE edu_student ADD COLUMN owner_id BIGINT", "edu_student.owner_id");
        alter("ALTER TABLE sys_user ADD COLUMN handover_to_id BIGINT", "sys_user.handover_to_id");
        alter("ALTER TABLE sys_user ADD COLUMN handover_at DATETIME", "sys_user.handover_at");

        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS crm_lead_wake_log ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "lead_id BIGINT NOT NULL,"
                    + "user_id BIGINT,"
                    + "channel VARCHAR(60),"
                    + "content VARCHAR(1000),"
                    + "result VARCHAR(500),"
                    + "created_at DATETIME)");
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS sys_handover ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "from_user_id BIGINT,"
                    + "from_user_name VARCHAR(80),"
                    + "to_user_id BIGINT,"
                    + "to_user_name VARCHAR(80),"
                    + "scopes VARCHAR(200),"
                    + "counts_json VARCHAR(1000),"
                    + "reason VARCHAR(500),"
                    + "created_by BIGINT,"
                    + "created_at DATETIME)");
        } catch (Exception e) {
            log.warn("p1 tables create failed: {}", e.getMessage());
        }

        try {
            // 老学员没有分管人：按已签约线索的负责人回填，离职交接才能带走这些学员
            jdbcTemplate.update("UPDATE edu_student SET owner_id = ("
                    + "SELECT owner_id FROM crm_lead WHERE crm_lead.student_id = edu_student.id "
                    + "AND crm_lead.owner_id IS NOT NULL LIMIT 1) "
                    + "WHERE owner_id IS NULL AND EXISTS ("
                    + "SELECT 1 FROM crm_lead WHERE crm_lead.student_id = edu_student.id "
                    + "AND crm_lead.owner_id IS NOT NULL)");
        } catch (Exception e) {
            log.debug("backfill student owner skipped: {}", e.getMessage());
        }

        try {
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_lead_dormant ON crm_lead (org_id, dormant_flag)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_student_owner ON edu_student (org_id, owner_id)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_wake_log_lead ON crm_lead_wake_log (org_id, lead_id)");
        } catch (Exception e) {
            log.debug("p1 index skipped: {}", e.getMessage());
        }
        log.info("p1 dormant & handover schema ready");
    }

    private void alter(String sql, String label) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception e) {
            log.debug("{} skipped: {}", label, e.getMessage());
        }
    }
}
