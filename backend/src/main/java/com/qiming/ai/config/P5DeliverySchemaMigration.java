package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * P5 闭环补全：消息送达状态与重试、转介绍奖励通知时间、问卷回访结果回写
 */
@Slf4j
@Component
@Order(37)
@RequiredArgsConstructor
public class P5DeliverySchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        // 家长触达结果：微信/短信是否送达、失败原因与重试次数
        alter("ALTER TABLE msg_notification ADD COLUMN IF NOT EXISTS deliver_status VARCHAR(20) DEFAULT 'PENDING'");
        alter("ALTER TABLE msg_notification ADD COLUMN IF NOT EXISTS deliver_channel VARCHAR(20)");
        alter("ALTER TABLE msg_notification ADD COLUMN IF NOT EXISTS deliver_error VARCHAR(300)");
        alter("ALTER TABLE msg_notification ADD COLUMN IF NOT EXISTS retry_count INT DEFAULT 0");
        alter("ALTER TABLE msg_notification ADD COLUMN IF NOT EXISTS delivered_at DATETIME");

        // 问卷低分回访：谁在什么时间回访、结论是什么
        alter("ALTER TABLE edu_survey ADD COLUMN IF NOT EXISTS follow_up_at DATETIME");
        alter("ALTER TABLE edu_survey ADD COLUMN IF NOT EXISTS follow_up_by BIGINT");
        alter("ALTER TABLE edu_survey ADD COLUMN IF NOT EXISTS follow_up_result VARCHAR(300)");

        // 转介绍奖励通知时间，避免重复打扰推荐人
        alter("ALTER TABLE crm_referral ADD COLUMN IF NOT EXISTS reward_notice_at DATETIME");

        try {
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_notify_deliver "
                    + "ON msg_notification (deliver_status, retry_count)");
        } catch (Exception e) {
            log.debug("p5 index skipped: {}", e.getMessage());
        }
        log.info("p5 delivery schema ready");
    }

    /**
     * H2 支持 ADD COLUMN IF NOT EXISTS，MySQL 不支持，失败后退回普通写法，靠报错保证幂等
     */
    private void alter(String sql) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception e) {
            String fallback = sql.replace("ADD COLUMN IF NOT EXISTS", "ADD COLUMN")
                    .replace("CREATE INDEX IF NOT EXISTS", "CREATE INDEX");
            try {
                jdbcTemplate.execute(fallback);
            } catch (Exception ignored) {
                log.debug("p5 alter skipped: {}", ignored.getMessage());
            }
        }
    }
}
