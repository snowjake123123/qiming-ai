package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 家校闭环补齐：反馈已读时间 + 提醒真实送达结果
 */
@Slf4j
@Component
@Order(41)
@RequiredArgsConstructor
public class FeedbackNoticeSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            // 家长首次打开反馈分享链接的时间，用于「已读/未读」与 48 小时未读提醒
            jdbcTemplate.execute("ALTER TABLE edu_feedback ADD COLUMN viewed_at DATETIME");
        } catch (Exception ignored) {
            // 字段已存在
        }
        try {
            // 提醒真实发送失败的原因，便于老师判断是没绑定还是渠道异常
            jdbcTemplate.execute("ALTER TABLE edu_notice ADD COLUMN deliver_error VARCHAR(480)");
        } catch (Exception ignored) {
            // 字段已存在
        }
        log.info("feedback read / notice delivery schema ready");
    }
}
