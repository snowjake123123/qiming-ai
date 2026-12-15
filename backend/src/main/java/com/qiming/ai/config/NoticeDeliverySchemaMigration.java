package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 提醒触达回执：记录最终通道、通道尝试链、送达状态、外部 messageId 与点击时间
 */
@Slf4j
@Component
@Order(46)
@RequiredArgsConstructor
public class NoticeDeliverySchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        // 送达状态：SENT 已提交成功 / DELIVERED 已送达 / FAILED 全部通道失败 / CLICKED 家长已打开
        try {
            jdbcTemplate.execute("ALTER TABLE edu_notice ADD COLUMN deliver_status VARCHAR(20)");
        } catch (Exception ignored) {
            // 字段已存在
        }
        // 通道尝试链：JSON 数组，逐条记录每个通道的结果、失败原因、外部 messageId 与时间
        try {
            jdbcTemplate.execute("ALTER TABLE edu_notice ADD COLUMN channel_trace VARCHAR(1500)");
        } catch (Exception ignored) {
            // 字段已存在
        }
        try {
            jdbcTemplate.execute("ALTER TABLE edu_notice ADD COLUMN external_msg_id VARCHAR(120)");
        } catch (Exception ignored) {
            // 字段已存在
        }
        try {
            jdbcTemplate.execute("ALTER TABLE edu_notice ADD COLUMN delivered_at DATETIME");
        } catch (Exception ignored) {
            // 字段已存在
        }
        try {
            jdbcTemplate.execute("ALTER TABLE edu_notice ADD COLUMN clicked_at DATETIME");
        } catch (Exception ignored) {
            // 字段已存在
        }
        log.info("notice delivery receipt schema ready");
    }
}
