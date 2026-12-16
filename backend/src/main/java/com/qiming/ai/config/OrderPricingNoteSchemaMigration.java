package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 订单备注列扩容：pricing_note 原先只有 200 字符，同一订单多次赠课撤销 / 审批备注追加后会溢出。
 * 这里优先放宽成 TEXT，H2 与 MySQL 两种写法都试一遍；都不行再退化为 VARCHAR(2000)。
 * 迁移幂等：列已存在且已足够宽时 DDL 不会改变数据。
 */
@Slf4j
@Component
@Order(65)
@RequiredArgsConstructor
public class OrderPricingNoteSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        // 老库可能还没有这一列（由 0 元单迁移创建），先补齐
        addColumnIfMissing();
        if (widen("ALTER TABLE edu_order ALTER COLUMN pricing_note SET DATA TYPE TEXT")) {
            log.info("edu_order.pricing_note widened to TEXT");
            return;
        }
        if (widen("ALTER TABLE edu_order MODIFY COLUMN pricing_note TEXT")) {
            log.info("edu_order.pricing_note widened to TEXT (mysql syntax)");
            return;
        }
        if (widen("ALTER TABLE edu_order ALTER COLUMN pricing_note SET DATA TYPE VARCHAR(2000)")) {
            log.info("edu_order.pricing_note widened to VARCHAR(2000)");
            return;
        }
        if (widen("ALTER TABLE edu_order MODIFY COLUMN pricing_note VARCHAR(2000)")) {
            log.info("edu_order.pricing_note widened to VARCHAR(2000) (mysql syntax)");
            return;
        }
        log.warn("edu_order.pricing_note 未能扩容，多次撤销备注仍可能受 200 字符限制");
    }

    private void addColumnIfMissing() {
        try {
            jdbcTemplate.execute("ALTER TABLE edu_order ADD COLUMN pricing_note VARCHAR(2000)");
        } catch (Exception e) {
            // 列已存在：不需要处理
        }
    }

    private boolean widen(String ddl) {
        try {
            jdbcTemplate.execute(ddl);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
