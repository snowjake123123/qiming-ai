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
import java.util.Map;

/**
 * 校区级支付配置迁移（多商户改造）。
 *
 * <p>新增 {@code pay_campus_config}（唯一键 {@code (org_id, campus_id)}，{@code campus_id = 0} 为总部），
 * 把历史 {@code org_setting.pay.wechat.*} 的机构级配置原样迁到总部校区；其他校区没有记录，
 * 默认在线支付关闭。支付单 / 退款单 / 对账批次与差异补 {@code campus_id} 与 {@code mch_id}，
 * 旧数据统一回填为总部（0）。迁移幂等：表、索引、列、数据都按「已存在则跳过」处理。</p>
 *
 * <p>回滚（人工执行）：DROP TABLE pay_campus_config;
 * ALTER TABLE pay_order DROP COLUMN mch_id, DROP COLUMN campus_id;
 * ALTER TABLE pay_refund DROP COLUMN mch_id, DROP COLUMN campus_id;
 * ALTER TABLE pay_reconcile_batch DROP COLUMN mch_id, DROP COLUMN campus_id;
 * ALTER TABLE pay_reconcile_diff DROP COLUMN mch_id, DROP COLUMN campus_id;
 * 并恢复唯一索引 uk_pay_reconcile (org_id, bill_date, bill_type)。</p>
 */
@Slf4j
@Component
@Order(74)
@RequiredArgsConstructor
public class PayCampusConfigMigration implements ApplicationRunner {

    /** 14 项规格配置 + 线下收款 / 本地 mock 开关（与 PayConfigService 常量一致） */
    private static final String[][] SETTING_COLUMNS = {
            {"pay.wechat.enabled", "enabled"},
            {"pay.wechat.appId", "app_id"},
            {"pay.wechat.mchId", "mch_id"},
            {"pay.wechat.serialNo", "serial_no"},
            {"pay.wechat.privateKey", "private_key"},
            {"pay.wechat.apiV3Key", "api_v3_key"},
            {"pay.wechat.platformCert", "platform_cert"},
            {"pay.wechat.notifyUrl", "notify_url"},
            {"pay.wechat.refundNotifyUrl", "refund_notify_url"},
            {"pay.wechat.h5Domain", "h5_domain"},
            {"pay.wechat.brandName", "brand_name"},
            {"pay.wechat.reconcile.enabled", "reconcile_enabled"},
            {"pay.wechat.reconcile.cron", "reconcile_cron"},
            {"pay.offline.enabled", "offline_enabled"},
            {"pay.mock.enabled", "mock_enabled"}
    };

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        createConfigTable();
        ensureIndex("uk_pay_campus_config", "pay_campus_config", "(org_id, campus_id)", true);
        addColumn("pay_order", "campus_id", "BIGINT");
        addColumn("pay_order", "mch_id", "VARCHAR(32)");
        addColumn("pay_refund", "campus_id", "BIGINT");
        addColumn("pay_refund", "mch_id", "VARCHAR(32)");
        addColumn("pay_reconcile_batch", "campus_id", "BIGINT");
        addColumn("pay_reconcile_batch", "mch_id", "VARCHAR(32)");
        addColumn("pay_reconcile_diff", "campus_id", "BIGINT");
        addColumn("pay_reconcile_diff", "mch_id", "VARCHAR(32)");
        // 微信支付公钥模式（新商户号默认）：公钥 ID 与公钥成对保存；老系统平台证书模式 public_key_id 留空
        addColumn("pay_campus_config", "public_key_id", "VARCHAR(64)");
        replaceBatchUniqueIndex();
        ensureIndex("idx_pay_order_campus", "pay_order", "(org_id, campus_id, status)", false);
        ensureIndex("idx_pay_refund_campus", "pay_refund", "(org_id, campus_id, status)", false);
        ensureIndex("idx_pay_diff_campus", "pay_reconcile_diff", "(org_id, campus_id, status)", false);
        migrateOrgSettingToHq();
        backfillLegacyCampus();
        log.info("pay campus config ready: pay_campus_config / campus_id + mch_id on pay_order / pay_refund / reconcile");
    }

    private void createConfigTable() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS pay_campus_config ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "campus_id BIGINT NOT NULL DEFAULT 0,"
                    + "enabled VARCHAR(1) NOT NULL DEFAULT '0',"
                    + "app_id VARCHAR(64),"
                    + "mch_id VARCHAR(32),"
                    + "serial_no VARCHAR(64),"
                    + "private_key TEXT,"
                    + "api_v3_key TEXT,"
                    + "platform_cert TEXT,"
                    + "public_key_id VARCHAR(64),"
                    + "notify_url VARCHAR(255),"
                    + "refund_notify_url VARCHAR(255),"
                    + "h5_domain VARCHAR(128),"
                    + "brand_name VARCHAR(64),"
                    + "reconcile_enabled VARCHAR(1) NOT NULL DEFAULT '1',"
                    + "reconcile_cron VARCHAR(64),"
                    + "offline_enabled VARCHAR(1) NOT NULL DEFAULT '1',"
                    + "mock_enabled VARCHAR(1) NOT NULL DEFAULT '0',"
                    + "created_at DATETIME NOT NULL,"
                    + "updated_at DATETIME NOT NULL)");
        } catch (Exception e) {
            log.debug("pay_campus_config exists: {}", e.getMessage());
        }
    }

    /**
     * 历史机构级配置迁到总部校区（campus_id = 0）。只在该机构还没有总部记录时插入一次，
     * 已经有记录（哪怕是后来人工保存的）不会被覆盖，保证可重复执行。
     */
    private void migrateOrgSettingToHq() {
        List<Map<String, Object>> orgs;
        try {
            orgs = jdbcTemplate.queryForList(
                    "SELECT DISTINCT org_id FROM org_setting WHERE setting_key LIKE 'pay.%'");
        } catch (Exception e) {
            log.debug("pay setting scan skipped: {}", e.getMessage());
            return;
        }
        int migrated = 0;
        for (Map<String, Object> org : orgs) {
            Long orgId = org.get("org_id") == null ? null : Long.parseLong(String.valueOf(org.get("org_id")));
            if (orgId == null || hasHqConfig(orgId)) {
                continue;
            }
            StringBuilder columns = new StringBuilder("org_id, campus_id, created_at, updated_at");
            StringBuilder values = new StringBuilder("?, ?, ?, ?");
            List<Object> args = new java.util.ArrayList<>();
            args.add(orgId);
            args.add(0L);
            args.add(LocalDateTime.now());
            args.add(LocalDateTime.now());
            for (String[] pair : SETTING_COLUMNS) {
                String value = settingValue(orgId, pair[0]);
                // 密钥按密文原样搬运，日志与迁移脚本都不出现明文
                columns.append(", ").append(pair[1]);
                values.append(", ?");
                args.add(value == null ? "" : value);
            }
            try {
                jdbcTemplate.update("INSERT INTO pay_campus_config (" + columns + ") VALUES (" + values + ")",
                        args.toArray());
                migrated++;
            } catch (Exception e) {
                log.warn("pay campus config migrate org={} failed: {}", orgId, e.getMessage());
            }
        }
        if (migrated > 0) {
            log.info("pay campus config migrated {} org(s) from org_setting to campus 0", migrated);
        }
    }

    private boolean hasHqConfig(Long orgId) {
        // 机构已经配置过任一校区（含校区级配置与后续从 0 迁到真实总部校区的记录）就不再重复导入，
        // 否则迁移把 0 搬到真实总部校区后，下次启动又会在 0 生成一条旧配置
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT id FROM pay_campus_config WHERE org_id = ? LIMIT 1", orgId);
            return !rows.isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    private String settingValue(Long orgId, String key) {
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT setting_value FROM org_setting WHERE org_id = ? AND setting_key = ? LIMIT 1",
                    orgId, key);
            return rows.isEmpty() || rows.get(0).get("setting_value") == null
                    ? "" : String.valueOf(rows.get(0).get("setting_value"));
        } catch (Exception e) {
            return "";
        }
    }

    /** 旧数据没有校区：一律归到总部，并尽量按总部商户号回填 mchid */
    private void backfillLegacyCampus() {
        backfill("UPDATE pay_order SET campus_id = 0 WHERE campus_id IS NULL");
        backfill("UPDATE pay_refund SET campus_id = 0 WHERE campus_id IS NULL");
        backfill("UPDATE pay_reconcile_batch SET campus_id = 0 WHERE campus_id IS NULL");
        backfill("UPDATE pay_reconcile_diff SET campus_id = 0 WHERE campus_id IS NULL");
        backfill("UPDATE pay_order SET mch_id = (SELECT c.mch_id FROM pay_campus_config c"
                + " WHERE c.org_id = pay_order.org_id AND c.campus_id = pay_order.campus_id) WHERE mch_id IS NULL");
        backfill("UPDATE pay_refund SET mch_id = (SELECT c.mch_id FROM pay_campus_config c"
                + " WHERE c.org_id = pay_refund.org_id AND c.campus_id = pay_refund.campus_id) WHERE mch_id IS NULL");
        backfill("UPDATE pay_reconcile_batch SET mch_id = (SELECT c.mch_id FROM pay_campus_config c"
                + " WHERE c.org_id = pay_reconcile_batch.org_id AND c.campus_id = pay_reconcile_batch.campus_id)"
                + " WHERE mch_id IS NULL");
    }

    private void backfill(String sql) {
        try {
            jdbcTemplate.update(sql);
        } catch (Exception e) {
            log.debug("pay campus backfill skipped: {}", e.getMessage());
        }
    }

    /**
     * 批次唯一键从 (org_id, bill_date, bill_type) 改为带校区的四元组；
     * 旧索引必须先删，否则同一天只能有一个校区对账。
     */
    private void replaceBatchUniqueIndex() {
        dropIndex("uk_pay_reconcile", "pay_reconcile_batch");
        ensureIndex("uk_pay_reconcile_campus", "pay_reconcile_batch",
                "(org_id, campus_id, bill_date, bill_type)", true);
    }

    private void addColumn(String table, String column, String definition) {
        try {
            jdbcTemplate.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
            log.info("{}.{} column added", table, column);
        } catch (Exception ignored) {
            log.debug("{}.{} exists", table, column);
        }
    }

    private void dropIndex(String name, String table) {
        try {
            jdbcTemplate.execute("DROP INDEX IF EXISTS " + name);
        } catch (Exception ignored) {
            // MySQL 不支持 DROP INDEX IF EXISTS / 直接 DROP INDEX，需要 ALTER TABLE
        }
        try {
            jdbcTemplate.execute("ALTER TABLE " + table + " DROP INDEX " + name);
        } catch (Exception ignored) {
            log.debug("index {} already dropped or unsupported", name);
        }
    }

    private void ensureIndex(String name, String table, String columns, boolean unique) {
        String prefix = unique ? "CREATE UNIQUE INDEX IF NOT EXISTS " : "CREATE INDEX IF NOT EXISTS ";
        try {
            jdbcTemplate.execute(prefix + name + " ON " + table + " " + columns);
        } catch (Exception e) {
            String fallback = (unique ? "CREATE UNIQUE INDEX " : "CREATE INDEX ")
                    + name + " ON " + table + " " + columns;
            try {
                jdbcTemplate.execute(fallback);
            } catch (Exception ignored) {
                log.debug("pay index skipped {}: {}", name, ignored.getMessage());
            }
        }
    }
}
