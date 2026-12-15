package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * P2-16 学员积分 / 会员体系：积分流水与积分礼品
 */
@Slf4j
@Component
@Order(49)
@RequiredArgsConstructor
public class PointsSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        // 积分流水：正数加分、负数扣分，余额 = 该学员全部流水求和
        alter("CREATE TABLE IF NOT EXISTS edu_points_log ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "student_id BIGINT NOT NULL,"
                + "type VARCHAR(20) NOT NULL,"
                + "points INT DEFAULT 0,"
                + "reason VARCHAR(200),"
                + "ref_type VARCHAR(20),"
                + "ref_id BIGINT,"
                + "biz_key VARCHAR(80),"
                + "operator_id BIGINT,"
                + "created_at DATETIME)");

        // 积分礼品：GIFT 实体礼品 / LESSON 兑换赠送课时，status ON 在售 / OFF 下架
        alter("CREATE TABLE IF NOT EXISTS edu_points_goods ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "name VARCHAR(120) NOT NULL,"
                + "points INT DEFAULT 0,"
                + "stock INT DEFAULT 0,"
                + "type VARCHAR(20) DEFAULT 'GIFT',"
                + "status VARCHAR(20) DEFAULT 'ON',"
                + "created_at DATETIME)");

        // 兑换履约单：GIFT 实物需校区线下标记已领取；LESSON 课时兑换即自动发放，直接 FULFILLED。
        // CANCELED 表示已取消并退回积分，重复取消 / 重复履约均按当前状态幂等处理。
        alter("CREATE TABLE IF NOT EXISTS edu_points_redemption ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "student_id BIGINT NOT NULL,"
                + "goods_id BIGINT NOT NULL,"
                + "goods_name VARCHAR(120) NOT NULL,"
                + "points INT NOT NULL DEFAULT 0,"
                + "status VARCHAR(20) NOT NULL DEFAULT 'PENDING',"
                + "fulfilled_by BIGINT,"
                + "fulfilled_at DATETIME,"
                + "created_at DATETIME)");
        alter("CREATE INDEX IF NOT EXISTS idx_points_redemption_status "
                + "ON edu_points_redemption (org_id, status, id)");
        alter("CREATE INDEX IF NOT EXISTS idx_points_redemption_student "
                + "ON edu_points_redemption (org_id, student_id, id)");

        // 保留普通 ref 查询索引；自动加分的唯一约束使用下面的 biz_key，
        // 兑换流水 ref_type=GOODS 仍允许同一学员重复兑换同一礼品
        alter("CREATE INDEX IF NOT EXISTS idx_points_ref ON edu_points_log (org_id, ref_type, ref_id)");
        // 老流水 biz_key 保持 NULL，不删历史账；新自动加分写 CHECKIN:id / HOMEWORK:id。
        // MySQL / H2 的唯一索引均允许多个 NULL，因此手动调整与多次兑换不受限制。
        alter("ALTER TABLE edu_points_log ADD COLUMN IF NOT EXISTS biz_key VARCHAR(80)");
        alter("CREATE UNIQUE INDEX IF NOT EXISTS uk_points_biz_key ON edu_points_log (org_id, biz_key)");
        alter("CREATE INDEX IF NOT EXISTS idx_points_student ON edu_points_log (org_id, student_id, id)");
        alter("CREATE INDEX IF NOT EXISTS idx_points_goods_status ON edu_points_goods (org_id, status)");
        log.info("points schema ready");
    }

    /**
     * MySQL 不支持 CREATE INDEX IF NOT EXISTS，退回普通写法靠报错保证幂等
     */
    private void alter(String sql) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception e) {
            String fallback = sql.replace("CREATE INDEX IF NOT EXISTS", "CREATE INDEX")
                    .replace("CREATE UNIQUE INDEX IF NOT EXISTS", "CREATE UNIQUE INDEX")
                    .replace("ADD COLUMN IF NOT EXISTS", "ADD COLUMN");
            try {
                jdbcTemplate.execute(fallback);
            } catch (Exception ignored) {
                log.debug("points alter skipped: {}", ignored.getMessage());
            }
        }
    }
}
