package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 订单定价方式与课程课时单价。
 * <p>
 * 1) edu_order.pricing_mode：0 元单必须能区分「赠课 / 全额减免 / 待定价」，
 * 待定价单冻结课时、不计应收，家长取消时才知道回收多少课时；
 * 2) edu_course.unit_price：开单时按「课时 × 单价 − 优惠」自动带出应收。
 */
@Slf4j
@Component
@Order(60)
@RequiredArgsConstructor
public class OrderPricingSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        int orderColumn = addColumn("edu_order", "pricing_mode", "VARCHAR(20)");
        int courseColumn = addColumn("edu_course", "unit_price", "DECIMAL(12,2)");
        // 历史网报 0 元单：价格未配置、还没收款，统一标为待定价，家长端可自助取消
        int backfilled = 0;
        try {
            backfilled = jdbcTemplate.update("UPDATE edu_order SET pricing_mode = 'PENDING_PRICING' "
                    + "WHERE pricing_mode IS NULL AND status = 'UNPAID' AND COALESCE(paid, 0) = 0 "
                    + "AND remark LIKE '网报商城%'");
            // 其余历史 0 元单（试听转化、赠课等）统一标为赠课，保证 0 元单必带定价方式
            backfilled += jdbcTemplate.update("UPDATE edu_order SET pricing_mode = 'GIFT' "
                    + "WHERE pricing_mode IS NULL AND COALESCE(paid, 0) = 0 "
                    + "AND COALESCE(amount, 0) - COALESCE(discount, 0) <= 0 AND COALESCE(lessons, 0) > 0");
        } catch (Exception e) {
            log.warn("pricing mode backfill skipped: {}", e.getMessage());
        }
        if (orderColumn + courseColumn + backfilled > 0) {
            log.info("order pricing schema ready: orderColumn={}, courseColumn={}, backfilled={}",
                    orderColumn, courseColumn, backfilled);
        }
    }

    private int addColumn(String table, String column, String type) {
        try {
            jdbcTemplate.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + type);
            return 1;
        } catch (Exception e) {
            // 列已存在属于正常情况，下一次启动直接跳过
            return 0;
        }
    }
}
