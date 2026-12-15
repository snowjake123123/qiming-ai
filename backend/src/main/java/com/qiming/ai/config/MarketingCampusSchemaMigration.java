package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 营销物料与人员的校区归属：
 * 1) 渠道活码 / 礼品与体验课 / 内容工厂都加 campus_id，历史数据落到总部；
 * 2) 扫码自动建的线索按渠道所属校区回填，修掉「扫码聊天了但渠道转化线索一直是 0」；
 * 3) 企业员工统一归总部，各校区再自己新增本校区的人员。
 */
@Slf4j
@Component
@Order(15)
@RequiredArgsConstructor
public class MarketingCampusSchemaMigration implements ApplicationRunner {

    /** 需要校区隔离的营销表 */
    private static final List<String> MARKETING_TABLES = List.of("mkt_channel", "mkt_gift", "mkt_content");

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        for (String table : MARKETING_TABLES) {
            addColumn(table, "campus_id", "BIGINT");
        }
        createIndex("CREATE INDEX idx_channel_campus ON mkt_channel (org_id, campus_id)");
        createIndex("CREATE INDEX idx_gift_campus ON mkt_gift (org_id, campus_id)");
        createIndex("CREATE INDEX idx_content_campus ON mkt_content (org_id, campus_id)");
        backfillMarketingCampus();
        backfillLeadCampus();
        backfillStaffCampus();
        log.info("marketing campus schema ready");
    }

    /**
     * 营销物料没有校区时统一落到总部（机构第一个启用校区），保证切换校区后仍能看到历史物料
     */
    private void backfillMarketingCampus() {
        for (Long orgId : orgIds()) {
            Long headquarters = headquarters(orgId);
            if (headquarters == null) {
                continue;
            }
            for (String table : MARKETING_TABLES) {
                try {
                    jdbcTemplate.update("UPDATE " + table
                            + " SET campus_id = ? WHERE org_id = ? AND campus_id IS NULL", headquarters, orgId);
                } catch (Exception e) {
                    log.debug("marketing campus backfill {}.{} skipped: {}", table, orgId, e.getMessage());
                }
            }
        }
    }

    /**
     * 扫码归因建的线索此前没有校区，按渠道所属校区回填；渠道也没校区时落总部
     */
    private void backfillLeadCampus() {
        try {
            jdbcTemplate.update("UPDATE crm_lead SET campus_id ="
                    + " (SELECT c.campus_id FROM mkt_channel c"
                    + " WHERE c.org_id = crm_lead.org_id AND c.code = crm_lead.channel_code)"
                    + " WHERE campus_id IS NULL AND channel_code IS NOT NULL AND channel_code <> ''");
        } catch (Exception e) {
            log.debug("lead campus from channel skipped: {}", e.getMessage());
        }
        for (Long orgId : orgIds()) {
            Long headquarters = headquarters(orgId);
            if (headquarters == null) {
                continue;
            }
            try {
                jdbcTemplate.update("UPDATE crm_lead SET campus_id = ?"
                        + " WHERE org_id = ? AND campus_id IS NULL", headquarters, orgId);
            } catch (Exception e) {
                log.debug("lead campus fallback {} skipped: {}", orgId, e.getMessage());
            }
        }
    }

    /**
     * 企业员工（校长 / 招生顾问 / 老师）统一归总部，校区人员由校区在系统设置里自己维护
     */
    private void backfillStaffCampus() {
        for (Long orgId : orgIds()) {
            Long headquarters = headquarters(orgId);
            if (headquarters == null) {
                continue;
            }
            try {
                // 家长账号跟着孩子走，不按员工归总部，避免孩子换校区后家长端数据全部看不到
                jdbcTemplate.update("UPDATE sys_user SET campus_id = ?"
                        + " WHERE org_id = ? AND campus_id IS NULL AND role <> 'PARENT'", headquarters, orgId);
            } catch (Exception e) {
                log.debug("staff campus backfill {} skipped: {}", orgId, e.getMessage());
            }
        }
    }

    /**
     * 总部：优先取名字叫「总部」的校区，没有就用排序最靠前的启用校区
     */
    private Long headquarters(Long orgId) {
        try {
            List<Long> ids = jdbcTemplate.queryForList(
                    "SELECT id FROM sys_campus WHERE org_id = ? AND name = '总部' ORDER BY id ASC", Long.class, orgId);
            if (!ids.isEmpty()) {
                return ids.get(0);
            }
        } catch (Exception e) {
            log.debug("headquarters query skipped: {}", e.getMessage());
        }
        try {
            List<Long> ids = jdbcTemplate.queryForList(
                    "SELECT id FROM sys_campus WHERE org_id = ? ORDER BY status ASC, sort_no ASC, id ASC",
                    Long.class, orgId);
            return ids.isEmpty() ? null : ids.get(0);
        } catch (Exception e) {
            log.debug("fallback campus query skipped: {}", e.getMessage());
            return null;
        }
    }

    private List<Long> orgIds() {
        try {
            return jdbcTemplate.queryForList("SELECT id FROM sys_org", Long.class);
        } catch (Exception e) {
            log.warn("marketing campus migration skipped: {}", e.getMessage());
            return List.of();
        }
    }

    private void addColumn(String table, String column, String type) {
        try {
            jdbcTemplate.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + type);
        } catch (Exception e) {
            log.debug("marketing campus column {}.{} skipped: {}", table, column, e.getMessage());
        }
    }

    private void createIndex(String ddl) {
        try {
            jdbcTemplate.execute(ddl);
        } catch (Exception e) {
            log.debug("marketing campus index skipped: {}", e.getMessage());
        }
    }
}
