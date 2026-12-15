package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 渠道活码扫码统计：新增扫码明细表
 */
@Slf4j
@Component
@Order(23)
@RequiredArgsConstructor
public class ChannelScanSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS mkt_channel_scan ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "channel_id BIGINT NOT NULL,"
                    + "code VARCHAR(32),"
                    + "scan_id VARCHAR(64),"
                    + "ip VARCHAR(64),"
                    + "user_agent VARCHAR(300),"
                    + "converted_lead_id BIGINT,"
                    + "created_at DATETIME)");
            try {
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_channel_scan ON mkt_channel_scan "
                        + "(org_id, channel_id, scan_id)");
            } catch (Exception ignored) {
                // 索引已存在
            }
            log.info("channel scan schema ready");
        } catch (Exception e) {
            log.warn("channel scan schema create failed: {}", e.getMessage());
        }
    }
}
