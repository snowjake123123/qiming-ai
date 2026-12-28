package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 消息触达（规格第二节 2.2）：模板、发送日志、渠道配置、退订与读取状态。
 *
 * <p>msg_template 用 org_id=0 表示平台内置模板（唯一键要能生效，不用 NULL）；
 * msg_send_log 一次渠道尝试一行，event_id 把同一业务事件的多次尝试串起来；
 * msg_config 的密钥字段以 AES-GCM 密文落在 config_json，接口只回显掩码。</p>
 *
 * 回滚（人工执行）：DROP TABLE msg_optout; DROP TABLE msg_config; DROP TABLE msg_send_log; DROP TABLE msg_template;
 */
@Slf4j
@Component
@Order(73)
@RequiredArgsConstructor
public class MsgSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        createTemplate();
        createSendLog();
        createConfig();
        createOptout();
        // 发送记录增加触发人：顾问 / 老师只看自己触发的记录（校长、财务、平台管理员看全机构）
        ensureColumn("msg_send_log", "sender_id", "BIGINT NULL");
        ensureIndex("uk_msg_template", "msg_template", "(org_id, code, channel)", true);
        ensureIndex("idx_msg_log_query", "msg_send_log", "(org_id, template_code, created_at)", false);
        ensureIndex("idx_msg_log_ref", "msg_send_log", "(org_id, ref_type, ref_id)", false);
        ensureIndex("idx_msg_log_provider", "msg_send_log", "(provider_msg_id)", false);
        ensureIndex("idx_msg_log_retry", "msg_send_log", "(status, next_retry_at)", false);
        ensureIndex("uk_msg_config", "msg_config", "(org_id, channel)", true);
        seedTemplates();
        log.info("msg schema ready: msg_template / msg_send_log / msg_config / msg_optout");
    }

    private void createTemplate() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS msg_template ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL DEFAULT 0,"
                    + "code VARCHAR(48) NOT NULL,"
                    + "name VARCHAR(64) NOT NULL,"
                    + "channel VARCHAR(16) NOT NULL,"
                    + "channels VARCHAR(64),"
                    + "third_code VARCHAR(64),"
                    + "title VARCHAR(128),"
                    + "content TEXT NOT NULL,"
                    + "variables VARCHAR(500),"
                    + "enabled TINYINT NOT NULL DEFAULT 1,"
                    + "strong TINYINT NOT NULL DEFAULT 0,"
                    + "marketing TINYINT NOT NULL DEFAULT 0,"
                    + "created_at DATETIME NOT NULL,"
                    + "updated_at DATETIME NULL)");
        } catch (Exception e) {
            log.warn("create msg_template skipped: {}", e.getMessage());
        }
    }

    private void createSendLog() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS msg_send_log ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "event_id VARCHAR(40),"
                    + "template_code VARCHAR(48) NOT NULL,"
                    + "channel VARCHAR(16) NOT NULL,"
                    + "receiver_type VARCHAR(16) NOT NULL,"
                    + "receiver_id BIGINT NULL,"
                    + "phone VARCHAR(32) NULL,"
                    + "openid VARCHAR(64) NULL,"
                    + "ref_type VARCHAR(32) NULL,"
                    + "ref_id BIGINT NULL,"
                    + "variables TEXT NULL,"
                    + "content TEXT NULL,"
                    + "status VARCHAR(12) NOT NULL,"
                    + "provider_msg_id VARCHAR(64) NULL,"
                    + "error_code VARCHAR(64) NULL,"
                    + "error_msg VARCHAR(200) NULL,"
                    + "retry_count INT NOT NULL DEFAULT 0,"
                    + "next_retry_at DATETIME NULL,"
                    + "scheduled_at DATETIME NULL,"
                    + "sent_at DATETIME NULL,"
                    + "delivered_at DATETIME NULL,"
                    + "read_at DATETIME NULL,"
                    + "created_at DATETIME NOT NULL)");
        } catch (Exception e) {
            log.warn("create msg_send_log skipped: {}", e.getMessage());
        }
    }

    private void createConfig() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS msg_config ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "channel VARCHAR(16) NOT NULL,"
                    + "enabled TINYINT NOT NULL DEFAULT 0,"
                    + "config_json TEXT NULL,"
                    + "updated_by BIGINT NULL,"
                    + "updated_at DATETIME NOT NULL)");
        } catch (Exception e) {
            log.warn("create msg_config skipped: {}", e.getMessage());
        }
    }

    private void createOptout() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS msg_optout ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "receiver_type VARCHAR(16) NOT NULL,"
                    + "receiver_id BIGINT NOT NULL,"
                    + "marketing_enabled TINYINT NOT NULL DEFAULT 0,"
                    + "updated_at DATETIME NOT NULL)");
            ensureIndex("uk_msg_optout", "msg_optout", "(org_id, receiver_type, receiver_id)", true);
        } catch (Exception e) {
            log.warn("create msg_optout skipped: {}", e.getMessage());
        }
    }

    private record Template(String code, String name, String channel, String channels, String title,
                            String content, String variables, int strong, int marketing) {
    }

    private static final Template[] BUILT_IN = {
            new Template("ENROLL_SUCCESS", "报名成功", "WECHAT_MP", "WECHAT_MP,SMS,INBOX",
                    "报名成功通知",
                    "{{studentName}} 已成功报名 {{courseName}}，共 {{lessons}} 课时，实付 {{amount}} 元，"
                            + "校区 {{campusName}}，班主任 {{teacherName}}。",
                    "studentName,courseName,lessons,amount,campusName,teacherName", 1, 0),
            new Template("LESSON_REMIND", "待签到提醒", "WECHAT_MP", "WECHAT_MP,SMS,INBOX",
                    "上课提醒",
                    "{{studentName}} 于 {{lessonDate}} {{lessonTime}} 在 {{className}} 上课，"
                            + "老师 {{teacherName}}，地址 {{campusAddress}}。",
                    "studentName,lessonDate,lessonTime,className,teacherName,campusAddress", 0, 0),
            new Template("RENEW_EXPIRE", "续费到期提醒", "WECHAT_MP", "WECHAT_MP,SMS,INBOX",
                    "课时/有效期提醒",
                    "{{studentName}} 剩余 {{remainLessons}} 课时，{{expireDate}} 到期，"
                            + "课程顾问 {{advisorName}} 可协助续费。",
                    "studentName,remainLessons,expireDate,advisorName", 0, 1),
            new Template("REFUND_DONE", "退费完成", "WECHAT_MP", "WECHAT_MP,SMS,INBOX",
                    "退费完成通知",
                    "{{studentName}} 的退费 {{refundAmount}} 元已于 {{refundDate}} 退回，"
                            + "剩余可退 {{remainAmount}} 元。",
                    "studentName,refundAmount,refundDate,remainAmount", 1, 0),
            new Template("CONTRACT_SIGN", "合同待签署", "WECHAT_MP", "WECHAT_MP,INBOX",
                    "合同待签署",
                    "{{studentName}} 的合同 {{contractNo}} 待签署，请点击 {{signUrl}} 查看，{{expireTip}}。",
                    "studentName,contractNo,signUrl,expireTip", 1, 0),
            new Template("PAYROLL_PAID", "课酬发放", "WECHAT_MP", "WECHAT_MP,SMS,INBOX",
                    "课酬发放通知",
                    "{{teacherName}}，{{month}} 课酬 {{amount}} 元已发放，课时数 {{lessonCount}}。",
                    "teacherName,month,amount,lessonCount", 1, 0),
            new Template("GIFT_RECEIVED", "赠课到账", "WECHAT_MP", "WECHAT_MP,INBOX",
                    "赠课到账通知",
                    "{{studentName}} 获赠 {{lessons}} 课时，有效期至 {{expireDate}}。",
                    "studentName,lessons,expireDate", 1, 0),
            new Template("ARREARS_REMIND", "欠费提醒", "SMS", "SMS,INBOX",
                    "欠费提醒",
                    "{{studentName}} 的订单 {{orderNo}} 尚有 {{amount}} 元未支付，可点击 {{payUrl}} 支付。",
                    "studentName,amount,orderNo,payUrl", 0, 0),
            new Template("MAKEUP_NOTICE", "补课安排", "WECHAT_MP", "WECHAT_MP,SMS,INBOX",
                    "补课安排通知",
                    "{{studentName}} 补课安排：{{makeupDate}} {{makeupTime}}，班级 {{className}}。",
                    "studentName,makeupDate,makeupTime,className", 0, 0),
            new Template("LESSON_MISSED", "未点名提醒", "INBOX", "INBOX,WECHAT_MP",
                    "课次未点名",
                    "{{lessonDate}} {{lessonTime}} 的 {{className}} 尚未点名，请及时处理。",
                    "lessonDate,lessonTime,className", 0, 0),
            new Template("REFUND_FAILED", "退款失败", "INBOX", "INBOX",
                    "退款失败待处理",
                    "订单 {{orderNo}} 退款 {{amount}} 元失败：{{failReason}}，请尽快处理。",
                    "orderNo,amount,failReason", 1, 0),
            new Template("RECONCILE_DIFF", "对账差异", "INBOX", "INBOX,SMS",
                    "对账差异提醒",
                    "{{billDate}} 对账发现 {{diffCount}} 笔差异，合计 {{diffAmount}} 元，请及时处理。",
                    "billDate,diffCount,diffAmount", 1, 0),
            new Template("WECHAT_BIND_SUCCESS", "微信绑定成功", "INBOX", "INBOX",
                    "微信绑定成功",
                    "{{studentName}} 的家长微信已绑定成功，后续上课提醒、课后反馈可直接通过微信查看。",
                    "studentName", 1, 0)
    };

    private void seedTemplates() {
        java.time.LocalDateTime now = java.time.LocalDateTime.now();
        for (Template t : BUILT_IN) {
            Integer exists = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM msg_template WHERE org_id = 0 AND code = ?", Integer.class, t.code());
            if (exists != null && exists > 0) {
                continue;
            }
            jdbcTemplate.update("INSERT INTO msg_template(org_id, code, name, channel, channels, third_code,"
                            + " title, content, variables, enabled, strong, marketing, created_at) "
                            + "VALUES (0, ?, ?, ?, ?, NULL, ?, ?, ?, 1, ?, ?, ?)",
                    t.code(), t.name(), t.channel(), t.channels(), t.title(), t.content(), t.variables(),
                    t.strong(), t.marketing(), now);
        }
    }

    /** 已有库补列：新列只增不改，失败说明列已存在（MySQL 不支持 ADD COLUMN IF NOT EXISTS） */
    private void ensureColumn(String table, String column, String definition) {
        try {
            jdbcTemplate.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
        } catch (Exception e) {
            log.debug("msg column {}.{} already exists", table, column);
        }
    }

    private void ensureIndex(String name, String table, String columns, boolean unique) {
        try {
            jdbcTemplate.execute("CREATE " + (unique ? "UNIQUE " : "") + "INDEX IF NOT EXISTS "
                    + name + " ON " + table + " " + columns);
        } catch (Exception e) {
            log.warn("msg index {} skipped: {}", name, e.getMessage());
        }
    }
}
