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
                    + "SELECT org_id, parent_contract_id, contract_type, version, COUNT(*) FROM " + table
                    + " GROUP BY org_id, parent_contract_id, contract_type, version HAVING COUNT(*) > 1 "
                    + "清理后再重启：{}", name, e.getMessage());
        }
    }

    private void addColumn(String column, String type) {
        try {
            jdbcTemplate.execute("ALTER TABLE edu_contract ADD COLUMN " + column + " " + type);
        } catch (Exception e) {
            // 列已存在
        }
    }
}
