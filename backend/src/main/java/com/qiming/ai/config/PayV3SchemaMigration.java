package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 微信支付 APIv3 + 退款 + 日结对账（规格第一节 1.3）。
 *
 * <p>四张表：pay_order 一次支付尝试一行、pay_refund 与 edu_refund 一对一、
 * pay_reconcile_batch / pay_reconcile_diff 存日结批次与五类差异。
 * 唯一键是回调幂等的最后一道防线：out_trade_no / transaction_id / out_refund_no / refund_id
 * 以及 (org_id, bill_date, bill_type) 全部唯一。配置仍落在 org_setting（pay.wechat.*），
 * 私钥与 APIv3 密钥以 AES-GCM 密文保存，迁移不写入任何密钥。</p>
 *
 * 回滚（人工执行）：DROP TABLE pay_reconcile_diff; DROP TABLE pay_reconcile_batch;
 * DROP TABLE pay_refund; DROP TABLE pay_order; ALTER TABLE edu_refund DROP COLUMN refund_time, DROP COLUMN refund_channel;
 */
@Slf4j
@Component
@Order(72)
@RequiredArgsConstructor
public class PayV3SchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        createPayOrder();
        createPayRefund();
        createReconcileBatch();
        createReconcileDiff();
        ensureIndex("uk_pay_out_trade_no", "pay_order", "(out_trade_no)", true);
        ensureIndex("uk_pay_transaction_id", "pay_order", "(transaction_id)", true);
        ensureIndex("idx_pay_order_order", "pay_order", "(org_id, order_id, status)", false);
        ensureIndex("uk_pay_out_refund_no", "pay_refund", "(out_refund_no)", true);
        // 一笔退费可能跨多张原支付单退款：唯一键改为 (refund_id, pay_order_id)
        dropIndex("uk_pay_refund_id", "pay_refund");
        ensureIndex("uk_pay_refund_refund_order", "pay_refund", "(refund_id, pay_order_id)", true);
        ensureIndex("idx_pay_refund_status", "pay_refund", "(org_id, status)", false);
        addColumn("pay_order", "refunded", "DECIMAL(12,2) DEFAULT 0");
        addRefundColumn("refund_voucher_url", "VARCHAR(500)");
        ensureIndex("uk_pay_reconcile", "pay_reconcile_batch", "(org_id, bill_date, bill_type)", true);
        ensureIndex("idx_pay_diff_batch", "pay_reconcile_diff", "(batch_id, status)", false);
        // 退费单上的支付通道信息：异步退款回调完成后回写退款时间与渠道
        addRefundColumn("refund_time", "DATETIME");
        addRefundColumn("refund_channel", "VARCHAR(16)");
        log.info("pay v3 schema ready: pay_order / pay_refund / pay_reconcile_batch / pay_reconcile_diff");
    }

    private void createPayOrder() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS pay_order ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "order_id BIGINT NOT NULL,"
                    + "out_trade_no VARCHAR(64) NOT NULL,"
                    + "transaction_id VARCHAR(64),"
                    + "channel VARCHAR(16) NOT NULL,"
                    + "scene VARCHAR(16),"
                    + "amount DECIMAL(12,2) NOT NULL,"
                    + "status VARCHAR(16) NOT NULL,"
                    + "prepay_id VARCHAR(128),"
                    + "code_url VARCHAR(256),"
                    + "payer_openid VARCHAR(64),"
                    + "paid_at DATETIME,"
                    + "expire_at DATETIME,"
                    + "close_reason VARCHAR(32),"
                    + "raw_notify TEXT,"
                    + "created_at DATETIME NOT NULL,"
                    + "updated_at DATETIME NOT NULL)");
        } catch (Exception e) {
            log.debug("pay_order exists: {}", e.getMessage());
        }
    }

    private void createPayRefund() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS pay_refund ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "refund_id BIGINT NOT NULL,"
                    + "pay_order_id BIGINT NOT NULL,"
                    + "out_refund_no VARCHAR(64) NOT NULL,"
                    + "refund_id_wx VARCHAR(64),"
                    + "amount DECIMAL(12,2) NOT NULL,"
                    + "status VARCHAR(16) NOT NULL,"
                    + "fail_reason VARCHAR(128),"
                    + "success_at DATETIME,"
                    + "raw_notify TEXT,"
                    + "created_at DATETIME NOT NULL,"
                    + "updated_at DATETIME NOT NULL)");
        } catch (Exception e) {
            log.debug("pay_refund exists: {}", e.getMessage());
        }
    }

    private void createReconcileBatch() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS pay_reconcile_batch ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "bill_date DATE NOT NULL,"
                    + "bill_type VARCHAR(16) NOT NULL,"
                    + "total_count INT NOT NULL DEFAULT 0,"
                    + "total_amount DECIMAL(14,2) NOT NULL DEFAULT 0,"
                    + "local_count INT NOT NULL DEFAULT 0,"
                    + "diff_count INT NOT NULL DEFAULT 0,"
                    + "status VARCHAR(16) NOT NULL,"
                    + "file_path VARCHAR(256),"
                    + "created_at DATETIME NOT NULL)");
        } catch (Exception e) {
            log.debug("pay_reconcile_batch exists: {}", e.getMessage());
        }
    }

    private void createReconcileDiff() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS pay_reconcile_diff ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "batch_id BIGINT NOT NULL,"
                    + "org_id BIGINT NOT NULL,"
                    + "diff_type VARCHAR(20) NOT NULL,"
                    + "out_trade_no VARCHAR(64),"
                    + "transaction_id VARCHAR(64),"
                    + "order_id BIGINT,"
                    + "wechat_amount DECIMAL(12,2),"
                    + "local_amount DECIMAL(12,2),"
                    + "status VARCHAR(16) NOT NULL,"
                    + "handle_type VARCHAR(20),"
                    + "handle_by BIGINT,"
                    + "handled_at DATETIME,"
                    + "remark VARCHAR(200),"
                    + "created_at DATETIME NOT NULL)");
        } catch (Exception e) {
            log.debug("pay_reconcile_diff exists: {}", e.getMessage());
        }
    }

    /**
     * H2 支持 CREATE UNIQUE INDEX IF NOT EXISTS，MySQL 不支持；退回普通语法靠报错兜底。
     * transaction_id 允许多行 NULL（MySQL / H2 唯一索引均允许），未支付的支付单不受影响。
     */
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

    private void addRefundColumn(String column, String definition) {
        addColumn("edu_refund", column, definition);
    }

    private void addColumn(String table, String column, String definition) {
        try {
            jdbcTemplate.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
            log.info("{}.{} column added", table, column);
        } catch (Exception ignored) {
            log.debug("{}.{} column exists", table, column);
        }
    }

    private void dropIndex(String name, String table) {
        try {
            jdbcTemplate.execute("DROP INDEX IF EXISTS " + name);
        } catch (Exception ignored) {
            try {
                jdbcTemplate.execute("ALTER TABLE " + table + " DROP INDEX " + name);
            } catch (Exception ignoredAgain) {
                log.debug("pay index drop skipped {}: {}", name, ignoredAgain.getMessage());
            }
        }
    }
}
