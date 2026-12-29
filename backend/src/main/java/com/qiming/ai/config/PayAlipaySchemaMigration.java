package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 支付宝接入新版校区级支付体系：
 * 新增 {@code pay_alipay_config}（唯一键 {@code (org_id, campus_id)}，{@code campus_id = 0} 为总部），
 * 并在 {@code pay_order} 上增加 {@code provider} 区分微信 / 支付宝（历史数据统一回填 WECHAT）。
 * 迁移幂等：表、索引、列、数据都按「已存在则跳过」处理。
 *
 * <p>回滚（人工执行）：DROP TABLE pay_alipay_config;
 * ALTER TABLE pay_order DROP COLUMN provider;</p>
 */
@Slf4j
@Component
@Order(75)
@RequiredArgsConstructor
public class PayAlipaySchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        createConfigTable();
        ensureIndex("uk_pay_alipay_campus_config", "pay_alipay_config", "(org_id, campus_id)", true);
        addPayOrderProvider();
        backfillProvider();
        widenCodeUrl();
        log.info("pay alipay schema ready: pay_alipay_config / pay_order.provider / code_url");
    }

    /**
     * 支付宝手机网站支付（wap.pay）与电脑网站支付（page.pay）的签名跳转链接约 900+ 字符，
     * 原 code_url VARCHAR(256) 存不下；放宽为 TEXT，H2 / MySQL 两种语法都尝试，迁移幂等。
     */
    private void widenCodeUrl() {
        String[] ddls = {
                "ALTER TABLE pay_order ALTER COLUMN code_url SET DATA TYPE TEXT",
                "ALTER TABLE pay_order MODIFY COLUMN code_url TEXT",
                "ALTER TABLE pay_order ALTER COLUMN code_url SET DATA TYPE VARCHAR(4000)",
                "ALTER TABLE pay_order MODIFY COLUMN code_url VARCHAR(4000)"
        };
        for (String ddl : ddls) {
            try {
                jdbcTemplate.execute(ddl);
                log.info("pay_order.code_url widened for Alipay signed URLs");
                return;
            } catch (Exception ignored) {
                // 尝试下一种方言
            }
        }
        log.warn("pay_order.code_url 未能扩容，支付宝长链接可能写入失败");
    }

    private void createConfigTable() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS pay_alipay_config ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "campus_id BIGINT NOT NULL DEFAULT 0,"
                    + "enabled VARCHAR(1) NOT NULL DEFAULT '0',"
                    + "app_id VARCHAR(64),"
                    + "private_key TEXT,"
                    + "public_key TEXT,"
                    + "notify_url VARCHAR(255),"
                    + "brand_name VARCHAR(64),"
                    + "reconcile_enabled VARCHAR(1) NOT NULL DEFAULT '1',"
                    + "reconcile_cron VARCHAR(64),"
                    + "mock_enabled VARCHAR(1) NOT NULL DEFAULT '0',"
                    + "created_at DATETIME NOT NULL,"
                    + "updated_at DATETIME NOT NULL)");
        } catch (Exception e) {
            log.debug("pay_alipay_config exists: {}", e.getMessage());
        }
    }

    private void addPayOrderProvider() {
        try {
            jdbcTemplate.execute("ALTER TABLE pay_order ADD COLUMN provider VARCHAR(16) DEFAULT 'WECHAT'");
            log.info("pay_order.provider column added");
        } catch (Exception ignored) {
            log.debug("pay_order.provider exists");
        }
    }

    private void backfillProvider() {
        try {
            jdbcTemplate.update("UPDATE pay_order SET provider = 'WECHAT' WHERE provider IS NULL OR provider = ''");
        } catch (Exception e) {
            log.debug("pay_order provider backfill skipped: {}", e.getMessage());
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
                log.debug("pay alipay index skipped {}: {}", name, ignored.getMessage());
            }
        }
    }
}
