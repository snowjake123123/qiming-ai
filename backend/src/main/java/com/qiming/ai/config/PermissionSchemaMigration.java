package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * P1-9 权限矩阵：org_setting.setting_value 原本只有 500 字符，存不下整份角色权限 JSON，
 * 这里按既有迁移类模式放宽列宽（H2 与 MySQL 两种写法都试一遍，失败只告警不影响启动）。
 */
@Slf4j
@Component
@Order(48)
@RequiredArgsConstructor
public class PermissionSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        if (widen("ALTER TABLE org_setting ALTER COLUMN setting_value SET DATA TYPE VARCHAR(16000)")) {
            log.info("org_setting.setting_value widened to VARCHAR(16000)");
            return;
        }
        if (widen("ALTER TABLE org_setting MODIFY COLUMN setting_value VARCHAR(16000)")) {
            log.info("org_setting.setting_value widened to VARCHAR(16000) (mysql syntax)");
            return;
        }
        log.warn("org_setting.setting_value 未能放宽，权限矩阵将受原列宽限制");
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
