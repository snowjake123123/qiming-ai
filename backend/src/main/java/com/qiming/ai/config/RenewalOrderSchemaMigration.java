package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 续费闭环：续费任务与收费单关联，收款到账后自动完成续费任务
 */
@Slf4j
@Component
@Order(9)
@RequiredArgsConstructor
public class RenewalOrderSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute("ALTER TABLE crm_renewal ADD COLUMN order_id BIGINT");
            log.info("renewal schema: order_id added");
        } catch (Exception e) {
            log.debug("renewal schema skip: {}", e.getMessage());
        }
    }
}
