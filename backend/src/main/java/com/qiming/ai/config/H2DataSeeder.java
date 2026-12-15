package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;

/**
 * H2 本地模式：仅在库为空时导入演示数据，保证重启后配置与业务数据不丢失
 */
@Slf4j
@Component
@Profile("h2")
@Order(1)
@RequiredArgsConstructor
public class H2DataSeeder implements ApplicationRunner {

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) throws Exception {
        Integer count = jdbcTemplate.queryForObject("select count(*) from sys_org", Integer.class);
        if (count != null && count > 0) {
            log.info("h2 data already present, skip seeding");
            return;
        }
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/data-h2.sql"));
            log.info("h2 seed data imported");
        }
        // 校区与推荐码回填由 CampusSchemaMigration / ReferralSchemaMigration 在迁移阶段完成
    }
}
