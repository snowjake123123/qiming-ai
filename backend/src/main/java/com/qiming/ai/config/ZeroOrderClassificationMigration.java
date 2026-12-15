package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 0 元单三分类落库：赠课审批留痕、标准价成本、待补录状态与赠送台账。
 *
 * 迁移规则（幂等，可重复执行）：
 * 1) 存量已结清（PAID）的 0 元单 → GIFT，审批人记 0（系统迁移），补赠送台账；
 * 2) 存量未结清的 0 元单 → PENDING_PRICING，状态同步 PENDING_PRICING，补录后移出；
 * 3) 已在台账里的订单不重复插入。
 *
 * 回滚（需人工执行，执行前先备份）：
 * UPDATE edu_order SET pricing_mode = NULL, status = 'PAID'
 *   WHERE pricing_mode = 'GIFT' AND gift_approved_by = 0;
 * UPDATE edu_order SET pricing_mode = NULL
 *   WHERE pricing_mode = 'PENDING_PRICING' AND pricing_note LIKE '%[ZERO_ORDER_MIGRATION]%';
 * DELETE FROM edu_gift_ledger WHERE approved_by = 0;
 */
@Slf4j
@Component
@Order(62)
@RequiredArgsConstructor
public class ZeroOrderClassificationMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        addColumn("edu_order", "gift_approved_by", "BIGINT");
        addColumn("edu_order", "gift_approved_at", "DATETIME");
        addColumn("edu_order", "standard_unit_price", "DECIMAL(12,2)");
        addColumn("edu_order", "gift_cost", "DECIMAL(12,2)");
        addColumn("edu_order", "pricing_note", "VARCHAR(200)");
        createGiftLedger();
        int migratedGift = migratePaidZeroOrdersToGift();
        int migratedPending = migrateUnpaidZeroOrdersToPending();
        int synced = syncPricingModeStatus();
        int ledgerRows = backfillGiftLedger();
        if (migratedGift + migratedPending + synced + ledgerRows > 0) {
            log.info("zero order classification migration: gift={}, pending={}, synced={}, ledger={}",
                    migratedGift, migratedPending, synced, ledgerRows);
        }
    }

    /**
     * 状态与定价方式对齐：历史路径（网报商城 / 手工补录）会出现
     * 「pricing_mode=PENDING_PRICING 但 status=UNPAID」或「GIFT 但状态仍是待补录」，
     * 导致待补录页签漏单 / 赠课审批入口不出现，这里按定价方式回写状态（幂等）
     */
    private int syncPricingModeStatus() {
        int rows = 0;
        try {
            rows += jdbcTemplate.update("UPDATE edu_order SET status = 'PENDING_PRICING' "
                    + "WHERE pricing_mode = 'PENDING_PRICING' "
                    + "AND status IN ('UNPAID', 'PARTIAL') AND COALESCE(paid, 0) = 0");
            rows += jdbcTemplate.update("UPDATE edu_order SET status = 'PENDING_GIFT' "
                    + "WHERE pricing_mode = 'GIFT' AND status = 'PENDING_PRICING' "
                    + "AND gift_approved_at IS NULL");
        } catch (Exception e) {
            log.warn("pricing mode status sync skipped: {}", e.getMessage());
        }
        return rows;
    }

    private int migratePaidZeroOrdersToGift() {
        int rows = 0;
        try {
            rows += jdbcTemplate.update("UPDATE edu_order SET pricing_mode = 'GIFT', "
                    + "gift_approved_by = COALESCE(gift_approved_by, 0), "
                    + "gift_approved_at = COALESCE(gift_approved_at, NOW()), "
                    + "pricing_note = CONCAT(COALESCE(pricing_note, ''), ' [ZERO_ORDER_MIGRATION] 系统迁移为赠课') "
                    + "WHERE COALESCE(amount, 0) - COALESCE(discount, 0) <= 0 "
                    + "AND status = 'PAID' AND COALESCE(pricing_mode, '') NOT IN ('GIFT', 'WAIVER', 'DISCOUNT')");
            // 早期迁移已标 GIFT 但没有审批时间的记录补齐，避免状态回算成待审批
            rows += jdbcTemplate.update("UPDATE edu_order SET "
                    + "gift_approved_by = COALESCE(gift_approved_by, 0), "
                    + "gift_approved_at = COALESCE(gift_approved_at, NOW()) "
                    + "WHERE pricing_mode = 'GIFT' AND status = 'PAID' AND gift_approved_at IS NULL");
        } catch (Exception e) {
            log.warn("zero order gift migration skipped: {}", e.getMessage());
        }
        return rows;
    }

    private int migrateUnpaidZeroOrdersToPending() {
        try {
            return jdbcTemplate.update("UPDATE edu_order SET pricing_mode = 'PENDING_PRICING', "
                    + "status = 'PENDING_PRICING', "
                    + "pricing_note = CONCAT(COALESCE(pricing_note, ''), ' [ZERO_ORDER_MIGRATION] 未支付转待补录') "
                    + "WHERE COALESCE(amount, 0) - COALESCE(discount, 0) <= 0 "
                    + "AND status IN ('UNPAID', 'PARTIAL') "
                    + "AND COALESCE(pricing_mode, '') <> 'PENDING_PRICING'");
        } catch (Exception e) {
            log.warn("zero order pending migration skipped: {}", e.getMessage());
            return 0;
        }
    }

    /**
     * 赠送台账补齐：单价优先取课程标准价，其次按订单原价 / 课时推算
     */
    private int backfillGiftLedger() {
        try {
            return jdbcTemplate.update("INSERT INTO edu_gift_ledger "
                    + "(org_id, campus_id, order_id, student_id, lessons, standard_unit_price, cost_amount, approved_by, remark, created_at) "
                    + "SELECT o.org_id, o.campus_id, o.id, o.student_id, COALESCE(o.lessons, 0), "
                    + "COALESCE(o.standard_unit_price, c.unit_price, 0), "
                    + "COALESCE(o.gift_cost, COALESCE(o.standard_unit_price, c.unit_price, 0) * COALESCE(o.lessons, 0)), "
                    + "COALESCE(o.gift_approved_by, 0), '系统迁移补记赠送台账', NOW() "
                    + "FROM edu_order o LEFT JOIN edu_course c ON c.id = o.course_id "
                    + "WHERE o.pricing_mode = 'GIFT' AND o.status = 'PAID' "
                    + "AND NOT EXISTS (SELECT 1 FROM edu_gift_ledger g WHERE g.order_id = o.id)");
        } catch (Exception e) {
            log.warn("gift ledger backfill skipped: {}", e.getMessage());
            return 0;
        }
    }

    private void createGiftLedger() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS edu_gift_ledger ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "campus_id BIGINT,"
                    + "order_id BIGINT NOT NULL,"
                    + "student_id BIGINT,"
                    + "lessons INT DEFAULT 0,"
                    + "standard_unit_price DECIMAL(12,2) DEFAULT 0,"
                    + "cost_amount DECIMAL(12,2) DEFAULT 0,"
                    + "approved_by BIGINT,"
                    + "remark VARCHAR(200),"
                    + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                    + "UNIQUE KEY uk_gift_order (order_id),"
                    + "KEY idx_gift_org (org_id, created_at)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        } catch (Exception e) {
            log.debug("gift ledger table exists");
        }
    }

    private void addColumn(String table, String column, String type) {
        try {
            jdbcTemplate.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + type);
        } catch (Exception e) {
            // 列已存在属于正常情况
        }
    }
}
