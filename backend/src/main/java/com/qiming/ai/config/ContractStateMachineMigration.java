package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 电子合同状态机与版本链：
 * DRAFT → PENDING_SIGN → SIGNED，另有 EXPIRED / VOID / SUPERSEDED。
 * 旧数据 UNSIGNED 统一迁移为 PENDING_SIGN；主合同版本号 v1，parent_contract_id 指向版本链根。
 *
 * 回滚（人工执行）：UPDATE edu_contract SET status = 'UNSIGNED' WHERE status = 'PENDING_SIGN';
 */
@Slf4j
@Component
@Order(64)
@RequiredArgsConstructor
public class ContractStateMachineMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        addColumn("contract_type", "VARCHAR(20) DEFAULT 'MAIN'");
        addColumn("parent_contract_id", "BIGINT");
        addColumn("version", "INT DEFAULT 1");
        addColumn("expire_at", "DATETIME");
        addColumn("voided_at", "DATETIME");
        addColumn("void_reason", "VARCHAR(200)");
        addColumn("superseded_by_id", "BIGINT");
        try {
            jdbcTemplate.update("UPDATE edu_contract SET status = 'PENDING_SIGN' WHERE status = 'UNSIGNED'");
            jdbcTemplate.update("UPDATE edu_contract SET contract_type = 'MAIN' WHERE contract_type IS NULL");
            jdbcTemplate.update("UPDATE edu_contract SET version = 1 WHERE version IS NULL");
        } catch (Exception e) {
            log.debug("contract status backfill skipped: {}", e.getMessage());
        }
        try {
            jdbcTemplate.execute("UPDATE edu_contract SET parent_contract_id = id WHERE parent_contract_id IS NULL AND contract_type = 'MAIN'");
        } catch (Exception e) {
            log.debug("contract parent backfill skipped: {}", e.getMessage());
        }
        // 幂等键：同一版本链 + 合同类型的版本号唯一，重签 / 补充协议不会生成重复版本
        ensureUniqueIndex("uk_contract_version", "edu_contract",
                "(org_id, parent_contract_id, contract_type, version)");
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
                    + "SELECT org_id, parent_contract_id, contract_type, version, COUNT(*) FROM " + table
                    + " GROUP BY org_id, parent_contract_id, contract_type, version HAVING COUNT(*) > 1 "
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

    private void addColumn(String column, String type) {
        try {
            jdbcTemplate.execute("ALTER TABLE edu_contract ADD COLUMN " + column + " " + type);
        } catch (Exception e) {
            // 列已存在
        }
    }
}
