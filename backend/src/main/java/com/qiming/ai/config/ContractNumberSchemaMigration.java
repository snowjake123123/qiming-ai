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
 * 合同编号与操作日志（规格第二节）：编号列、取号表、事件表。
 *
 * <p>编号规则 {@code HT-{机构简码}-{yyyyMM}-{0001}}，重签 {@code -V{n}}，补充协议 {@code -BC{n}}；
 * 取号在事务内锁 {@code edu_contract_seq} 行，允许跳号、禁止重号，靠
 * {@code uk_contract_no (org_id, contract_no)} 兜底。历史合同不在此自动回填，
 * 由 {@code POST /api/contracts/backfill} 先 dry-run 再执行（幂等 + 冲突日志）。</p>
 *
 * 回滚（人工执行）：DROP TABLE edu_contract_event / edu_contract_seq；
 * ALTER TABLE edu_contract DROP COLUMN contract_no, DROP COLUMN family_no；
 */
@Slf4j
@Component
@Order(67)
@RequiredArgsConstructor
public class ContractNumberSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        addColumn("contract_no", "VARCHAR(48)");
        addColumn("family_no", "VARCHAR(48)");
        createSeqTable();
        createEventTable();
        ensureIndex("uk_contract_no", "edu_contract", "(org_id, contract_no)", true);
        ensureIndex("idx_contract_family", "edu_contract", "(org_id, family_no, version)", false);
        fillOrgCode();
        log.info("contract number schema ready: seq/event tables and indexes checked");
    }

    private void createSeqTable() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS edu_contract_seq ("
                    + "org_id BIGINT NOT NULL,"
                    + "ym VARCHAR(6) NOT NULL,"
                    + "next_no INT NOT NULL,"
                    + "PRIMARY KEY (org_id, ym))");
        } catch (Exception e) {
            log.debug("edu_contract_seq exists: {}", e.getMessage());
        }
    }

    private void createEventTable() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS edu_contract_event ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "contract_id BIGINT NOT NULL,"
                    + "family_no VARCHAR(48),"
                    + "event_type VARCHAR(24) NOT NULL,"
                    + "from_status VARCHAR(20),"
                    + "to_status VARCHAR(20),"
                    + "operator_id BIGINT,"
                    + "operator_role VARCHAR(20),"
                    + "reason VARCHAR(200),"
                    + "ip VARCHAR(64),"
                    + "snapshot_json TEXT,"
                    + "created_at DATETIME NOT NULL)");
        } catch (Exception e) {
            log.debug("edu_contract_event exists: {}", e.getMessage());
        }
        ensureIndex("idx_contract_event", "edu_contract_event", "(org_id, contract_id, created_at)", false);
        ensureIndex("idx_contract_event_family", "edu_contract_event", "(org_id, family_no, created_at)", false);
    }

    /**
     * 机构简码：合同编号要用 org.code；没有的按 org_id 生成 O{4 位}，
     * 已有简码的机构不动，避免覆盖人工配置。
     */
    private void fillOrgCode() {
        try {
            List<Long> orgIds = jdbcTemplate.queryForList(
                    "SELECT id FROM sys_org WHERE code IS NULL OR code = ''", Long.class);
            for (Long orgId : orgIds) {
                String code = String.format("O%04d", Math.floorMod(orgId == null ? 0L : orgId, 10000L));
                jdbcTemplate.update("UPDATE sys_org SET code = ? WHERE id = ?", code, orgId);
            }
            if (!orgIds.isEmpty()) {
                log.info("org code backfilled: {} org(s)", orgIds.size());
            }
        } catch (Exception e) {
            log.warn("org code backfill skipped: {}", e.getMessage());
        }
    }

    private void addColumn(String column, String type) {
        try {
            jdbcTemplate.execute("ALTER TABLE edu_contract ADD COLUMN " + column + " " + type);
        } catch (Exception e) {
            // 列已存在属于正常情况
        }
    }

    /**
     * 索引幂等创建：先探测元数据（MySQL statistics / H2 indexes），
     * 建不上时给出排查 SQL，不阻断启动。
     */
    private void ensureIndex(String name, String table, String columns, boolean unique) {
        if (indexExists(name, table)) {
            return;
        }
        try {
            jdbcTemplate.execute("CREATE " + (unique ? "UNIQUE " : "") + "INDEX " + name
                    + " ON " + table + " " + columns);
            log.info("index {} created on {}", name, table);
        } catch (Exception e) {
            String message = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
            if (message.contains("already exists") || message.contains("1061")) {
                return;
            }
            String hint = "请先执行 SELECT org_id, contract_no, COUNT(*) FROM edu_contract "
                    + "WHERE contract_no IS NOT NULL GROUP BY org_id, contract_no HAVING COUNT(*) > 1 清理重复编号后重启";
            if (unique) {
                // 唯一索引是合同编号的最后一道防线，建不上不能静默降级：直接阻断启动
                throw new IllegalStateException("唯一索引 " + name + " 创建失败（" + table + " " + columns
                        + "），" + hint + "：", e);
            }
            log.warn("index {} 创建失败，通常是存在重复数据；{}：{}", name, hint, e.getMessage());
        }
    }

    private boolean indexExists(String name, String table) {
        String[][] probes = {
                {"statistics", "SELECT COUNT(*) FROM information_schema.statistics WHERE index_name = ? AND table_name = ?"},
                {"indexes", "SELECT COUNT(*) FROM information_schema.indexes WHERE index_name = ? AND table_name = ?"}};
        for (String[] probe : probes) {
            try {
                Integer exists = jdbcTemplate.queryForObject(probe[1], Integer.class, name, table);
                if (exists != null && exists > 0) {
                    return true;
                }
                return false;
            } catch (Exception e) {
                log.debug("index probe {} unavailable: {}", probe[0], e.getMessage());
            }
        }
        return false;
    }
}
