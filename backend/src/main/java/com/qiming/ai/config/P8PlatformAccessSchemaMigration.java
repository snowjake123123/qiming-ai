package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * P8：平台管理员代企业登录留痕表，记录企业、管理员、事由与时间
 */
@Slf4j
@Component
@Order(40)
@RequiredArgsConstructor
public class P8PlatformAccessSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        create("CREATE TABLE IF NOT EXISTS platform_access_log ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "admin_id BIGINT,"
                + "admin_name VARCHAR(80),"
                + "reason VARCHAR(500),"
                + "ip VARCHAR(60),"
                + "created_at DATETIME)");
        create("CREATE INDEX IF NOT EXISTS idx_platform_access_org ON platform_access_log (org_id, id)");
        log.info("p8 platform access schema ready");
    }

    /**
     * MySQL 不支持 CREATE INDEX IF NOT EXISTS，退回普通写法靠报错保证幂等
     */
    private void create(String sql) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception e) {
            String fallback = sql.replace("CREATE INDEX IF NOT EXISTS", "CREATE INDEX");
            try {
                jdbcTemplate.execute(fallback);
            } catch (Exception ignored) {
                log.debug("p8 alter skipped: {}", ignored.getMessage());
            }
        }
    }
}
