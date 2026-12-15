package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * P7 教具 / 物料库存与多校区调拨：物品档案、出入库流水、调拨单
 */
@Slf4j
@Component
@Order(39)
@RequiredArgsConstructor
public class P7InventorySchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        // 物品档案：按校区建卡，库存只能通过出入库与调拨变化
        alter("CREATE TABLE IF NOT EXISTS inv_item ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "campus_id BIGINT,"
                + "name VARCHAR(120),"
                + "category VARCHAR(32),"
                + "unit VARCHAR(16),"
                + "stock INT DEFAULT 0,"
                + "min_stock INT DEFAULT 0,"
                + "remark VARCHAR(500),"
                + "status INT DEFAULT 1,"
                + "created_at DATETIME)");

        // 出入库流水：每次库存变化都留 before / after，便于对账追溯
        alter("CREATE TABLE IF NOT EXISTS inv_record ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "item_id BIGINT,"
                + "campus_id BIGINT,"
                + "type VARCHAR(20),"
                + "qty INT,"
                + "before_stock INT,"
                + "after_stock INT,"
                + "ref_type VARCHAR(20),"
                + "ref_id BIGINT,"
                + "operator_id BIGINT,"
                + "remark VARCHAR(200),"
                + "created_at DATETIME)");

        // 调拨单：PENDING 待发货 → SHIPPED 在途 → DONE 已到货，PENDING 可取消
        alter("CREATE TABLE IF NOT EXISTS inv_transfer ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "from_campus_id BIGINT,"
                + "to_campus_id BIGINT,"
                + "item_id BIGINT,"
                + "qty INT,"
                + "status VARCHAR(20) DEFAULT 'PENDING',"
                + "remark VARCHAR(500),"
                + "created_by BIGINT,"
                + "created_at DATETIME,"
                + "shipped_at DATETIME,"
                + "done_at DATETIME)");

        alter("CREATE INDEX IF NOT EXISTS idx_inv_item_campus ON inv_item (org_id, campus_id)");
        alter("CREATE INDEX IF NOT EXISTS idx_inv_record_item ON inv_record (org_id, item_id, id)");
        alter("CREATE INDEX IF NOT EXISTS idx_inv_transfer_status ON inv_transfer (org_id, status)");
        log.info("p7 inventory schema ready");
    }

    /**
     * MySQL 不支持 CREATE INDEX IF NOT EXISTS，退回普通写法靠报错保证幂等
     */
    private void alter(String sql) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception e) {
            String fallback = sql.replace("CREATE INDEX IF NOT EXISTS", "CREATE INDEX");
            try {
                jdbcTemplate.execute(fallback);
            } catch (Exception ignored) {
                log.debug("p7 alter skipped: {}", ignored.getMessage());
            }
        }
    }
}
