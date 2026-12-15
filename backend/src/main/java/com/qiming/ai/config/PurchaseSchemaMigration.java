package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * P9 采购单：采购单 → 入库 → 库存流水闭环。
 * 采购单只管单据与金额，入库时统一写 inv_item / inv_record，库存账仍然只有一套。
 */
@Slf4j
@Component
@Order(55)
@RequiredArgsConstructor
public class PurchaseSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        // 采购单主表：DRAFT 草稿 → SUBMITTED 已提交 → RECEIVED 已入库；草稿与已提交可取消
        alter("CREATE TABLE IF NOT EXISTS edu_purchase_order ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "campus_id BIGINT,"
                + "supplier_name VARCHAR(120),"
                + "order_no VARCHAR(40),"
                + "status VARCHAR(20) DEFAULT 'DRAFT',"
                + "total_amount DECIMAL(12,2) DEFAULT 0,"
                + "remark VARCHAR(500),"
                + "created_by BIGINT,"
                + "created_at DATETIME,"
                + "received_at DATETIME)");

        // 采购明细：item_id 为空时按 item_name 匹配库存品，amount = quantity * unit_price
        alter("CREATE TABLE IF NOT EXISTS edu_purchase_item ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "purchase_id BIGINT NOT NULL,"
                + "item_id BIGINT,"
                + "item_name VARCHAR(120),"
                + "quantity INT DEFAULT 0,"
                + "unit_price DECIMAL(12,2) DEFAULT 0,"
                + "amount DECIMAL(12,2) DEFAULT 0)");

        // 供应商轻表：机构内按名称去重，够用即可，不做供应商档案体系
        alter("CREATE TABLE IF NOT EXISTS edu_purchase_supplier ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "name VARCHAR(120),"
                + "contact VARCHAR(60),"
                + "phone VARCHAR(30),"
                + "remark VARCHAR(300),"
                + "created_at DATETIME)");

        alter("CREATE INDEX IF NOT EXISTS idx_purchase_order_org ON edu_purchase_order (org_id, status, id)");
        alter("CREATE UNIQUE INDEX IF NOT EXISTS uk_purchase_order_no ON edu_purchase_order (org_id, order_no)");
        alter("CREATE INDEX IF NOT EXISTS idx_purchase_item_pid ON edu_purchase_item (purchase_id)");
        alter("CREATE UNIQUE INDEX IF NOT EXISTS uk_purchase_supplier_name ON edu_purchase_supplier (org_id, name)");
        // 应付状态与付款时间：已入库采购单可登记付款，并支持红冲作废
        column("ALTER TABLE edu_purchase_order ADD COLUMN pay_status VARCHAR(20) DEFAULT 'UNPAID'");
        column("ALTER TABLE edu_purchase_order ADD COLUMN paid_at DATETIME");
        log.info("purchase schema ready");
    }

    /**
     * 新增列：MySQL 不支持 ADD COLUMN IF NOT EXISTS，重复列直接忽略
     */
    private void column(String sql) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception ignored) {
            log.debug("purchase column skipped: {}", ignored.getMessage());
        }
    }

    /**
     * MySQL 不支持 CREATE INDEX IF NOT EXISTS，退回普通写法靠报错保证幂等
     */
    private void alter(String sql) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception e) {
            String fallback = sql.replace("CREATE INDEX IF NOT EXISTS", "CREATE INDEX")
                    .replace("CREATE UNIQUE INDEX IF NOT EXISTS", "CREATE UNIQUE INDEX");
            try {
                jdbcTemplate.execute(fallback);
            } catch (Exception ignored) {
                log.debug("purchase alter skipped: {}", ignored.getMessage());
            }
        }
    }
}
