package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * P0-5 优惠方案与价格策略：优惠方案主表 + 订单优惠使用记录
 * <p>
 * 优惠方案新建即待审批（PENDING），校长 / 平台管理员审批通过后才允许在订单上使用；
 * 每张订单只用一条优惠（不叠加），使用明细落在 edu_promotion_apply 上供订单与报表追溯。
 * 订单优惠金额复用 edu_order.discount（已有字段），不再冗余加列。
 */
@Slf4j
@Component
@Order(52)
@RequiredArgsConstructor
public class PromotionSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        // name / type 是 MySQL 关键字，统一用反引号包住，H2 同样兼容
        alter("CREATE TABLE IF NOT EXISTS edu_promotion ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "`name` VARCHAR(120) NOT NULL,"
                + "`type` VARCHAR(20) NOT NULL,"
                + "threshold_amount DECIMAL(12,2) DEFAULT 0,"
                + "discount_amount DECIMAL(12,2) DEFAULT 0,"
                + "discount_rate DECIMAL(6,2),"
                + "gift_desc VARCHAR(200),"
                + "start_at DATETIME,"
                + "end_at DATETIME,"
                + "`status` VARCHAR(20) DEFAULT 'PENDING',"
                + "approver_id BIGINT,"
                + "approved_at DATETIME,"
                + "created_by BIGINT,"
                + "created_at DATETIME)");

        // 订单优惠使用记录：一单一条，写明用了哪个方案、减了多少、送了什么
        alter("CREATE TABLE IF NOT EXISTS edu_promotion_apply ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "order_id BIGINT NOT NULL,"
                + "promotion_id BIGINT NOT NULL,"
                + "promotion_name VARCHAR(120),"
                + "discount_amount DECIMAL(12,2) DEFAULT 0,"
                + "gift_desc VARCHAR(200),"
                + "created_at DATETIME)");

        // 同一张订单只允许一条优惠记录：从库层面兜住「一单只用一条优惠」的口径
        alter("CREATE UNIQUE INDEX IF NOT EXISTS uk_promotion_apply_order ON edu_promotion_apply (order_id)");
        alter("CREATE INDEX IF NOT EXISTS idx_promotion_apply_promotion ON edu_promotion_apply (org_id, promotion_id)");
        alter("CREATE INDEX IF NOT EXISTS idx_promotion_org_status ON edu_promotion (org_id, `status`)");
        // 同一机构同状态不允许同名方案：并发重复提交时由数据库兜底，不再生成两条一样的方案
        alter("CREATE UNIQUE INDEX IF NOT EXISTS uk_promotion_org_name_status ON edu_promotion (org_id, `name`, `status`)");
        log.info("promotion schema ready");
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
                log.debug("promotion alter skipped: {}", ignored.getMessage());
            }
        }
    }
}
