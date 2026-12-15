package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * P0-4 家长端在线支付 + 电子合同 + 电子发票
 * <p>
 * 三张表都在这里建好：edu_payment 记录每一次支付单（微信 / 支付宝 / 线下 / 模拟），
 * edu_contract 存家长签署的电子合同，edu_invoice 存发票申请与开具结果。
 * 支付渠道的商户号、密钥等配置不进表，统一放 org_setting 的 payment_config（JSON）。
 */
@Slf4j
@Component
@Order(57)
@RequiredArgsConstructor
public class PaymentSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        alter("CREATE TABLE IF NOT EXISTS edu_payment ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "order_id BIGINT NOT NULL,"
                + "student_id BIGINT,"
                + "channel VARCHAR(16) NOT NULL,"
                + "amount DECIMAL(12,2) DEFAULT 0,"
                + "status VARCHAR(16) DEFAULT 'PENDING',"
                + "out_trade_no VARCHAR(64) NOT NULL,"
                + "trade_no VARCHAR(80),"
                + "pay_type VARCHAR(16),"
                + "prepay_info TEXT,"
                + "remark VARCHAR(500),"
                + "paid_at DATETIME,"
                + "created_at DATETIME,"
                + "updated_at DATETIME)");
        // 同一笔支付单只处理一次：回调、主动查询、模拟支付都以 out_trade_no 兜底幂等
        alter("CREATE UNIQUE INDEX IF NOT EXISTS uk_payment_out_trade_no ON edu_payment (out_trade_no)");
        alter("CREATE INDEX IF NOT EXISTS idx_payment_order ON edu_payment (org_id, order_id)");
        alter("CREATE INDEX IF NOT EXISTS idx_payment_status ON edu_payment (org_id, status, created_at)");

        alter("CREATE TABLE IF NOT EXISTS edu_contract ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "order_id BIGINT NOT NULL,"
                + "student_id BIGINT,"
                + "title VARCHAR(200),"
                + "content_html TEXT,"
                + "status VARCHAR(16) DEFAULT 'UNSIGNED',"
                + "signed_by VARCHAR(60),"
                + "signed_at DATETIME,"
                + "sign_ip VARCHAR(64),"
                + "pdf_url VARCHAR(500),"
                + "created_at DATETIME,"
                + "updated_at DATETIME)");
        alter("CREATE INDEX IF NOT EXISTS idx_contract_order ON edu_contract (org_id, order_id)");

        alter("CREATE TABLE IF NOT EXISTS edu_invoice ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "order_id BIGINT NOT NULL,"
                + "student_id BIGINT,"
                + "title VARCHAR(200),"
                + "tax_no VARCHAR(60),"
                + "amount DECIMAL(12,2) DEFAULT 0,"
                + "status VARCHAR(16) DEFAULT 'APPLIED',"
                + "invoice_no VARCHAR(60),"
                + "pdf_url VARCHAR(500),"
                + "remark VARCHAR(500),"
                + "applied_at DATETIME,"
                + "issued_at DATETIME,"
                + "created_at DATETIME)");
        alter("CREATE INDEX IF NOT EXISTS idx_invoice_order ON edu_invoice (org_id, order_id)");
        alter("CREATE INDEX IF NOT EXISTS idx_invoice_status ON edu_invoice (org_id, status)");
        // 历史对账修正：订单已整单退费但支付单仍为 PAID 的，统一迁移为 REFUNDED
        try {
            int fixed = jdbcTemplate.update("UPDATE edu_payment SET status = 'REFUNDED', updated_at = CURRENT_TIMESTAMP "
                    + "WHERE status = 'PAID' AND order_id IN (SELECT id FROM edu_order WHERE status = 'REFUNDED')");
            if (fixed > 0) {
                log.info("refunded order payments fixed: {}", fixed);
            }
        } catch (Exception e) {
            log.warn("payment status backfill skipped: {}", e.getMessage());
        }
        // 历史线下收款补支付单：早期收款没有落 edu_payment，退费与对账查不到支付记录，这里按订单实收补一张 OFFLINE 单。
        // 除已收清 / 已退费外，部分收款（PARTIAL）同样要有支付流水，否则大屏按支付流水聚合就比订单实收少
        try {
            int rows = jdbcTemplate.update("INSERT INTO edu_payment (org_id, order_id, student_id, channel, amount, status, "
                    + "out_trade_no, pay_type, remark, paid_at, created_at, updated_at) "
                    + "SELECT o.org_id, o.id, o.student_id, 'OFFLINE', o.paid, "
                    + "CASE WHEN o.status = 'REFUNDED' THEN 'REFUNDED' ELSE 'PAID' END, "
                    + "CONCAT('LEGACY', o.id), 'OFFLINE', '历史收款自动补录', COALESCE(o.paid_at, o.created_at), "
                    + "CURRENT_TIMESTAMP, CURRENT_TIMESTAMP FROM edu_order o "
                    + "WHERE o.paid > 0 AND o.status <> 'CANCELLED' "
                    + "AND NOT EXISTS (SELECT 1 FROM edu_payment p WHERE p.order_id = o.id)");
            if (rows > 0) {
                log.info("legacy offline payments backfilled: {}", rows);
            }
        } catch (Exception e) {
            log.warn("legacy payment backfill skipped: {}", e.getMessage());
        }
        // 已取消 / 已退费订单的历史备注清理：旧数据里仍留着「未收款，请补录金额与课时」，
        // 状态已经终结却还提示补录，列表与待办会对不上，这里只替换提示片段，保留退费金额等信息
        try {
            int cancelled = jdbcTemplate.update("UPDATE edu_order SET remark = REPLACE(remark, "
                    + "'未收款，请补录金额与课时', '报名已取消，无需补录') "
                    + "WHERE status = 'CANCELLED' AND remark LIKE '%请补录%'");
            // 另一种历史文案：试听转化自动生成，请补录课时与金额
            cancelled += jdbcTemplate.update("UPDATE edu_order SET remark = REPLACE(remark, "
                    + "'请补录课时与金额', '报名已取消，无需补录') "
                    + "WHERE status = 'CANCELLED' AND remark LIKE '%请补录%'");
            int refunded = jdbcTemplate.update("UPDATE edu_order SET remark = REPLACE(remark, "
                    + "'未收款，请补录金额与课时', '已退费，收款流程已关闭') "
                    + "WHERE status = 'REFUNDED' AND remark LIKE '%请补录%'");
            if (cancelled + refunded > 0) {
                log.info("closed order remarks cleaned: cancelled={}, refunded={}", cancelled, refunded);
            }
        } catch (Exception e) {
            log.warn("order remark cleanup skipped: {}", e.getMessage());
        }
        // 续费任务闭环：关联订单已收清，任务却还停在「待跟进 / 已联系」的历史数据统一收口，
        // 避免续费页显示风险正常、工作台却仍把学员算成高风险续费任务
        try {
            int closedRenewals = jdbcTemplate.update("UPDATE crm_renewal SET status = 'DONE', due_date = CURRENT_DATE "
                    + "WHERE status IN ('TODO', 'CONTACTED') AND order_id IN (SELECT o.id FROM edu_order o "
                    + "WHERE o.status = 'PAID' AND COALESCE(o.paid, 0) >= COALESCE(o.amount, 0) - COALESCE(o.discount, 0))");
            if (closedRenewals > 0) {
                log.info("renewal tasks closed after payment: {}", closedRenewals);
            }
        } catch (Exception e) {
            log.warn("renewal task backfill skipped: {}", e.getMessage());
        }
        // 历史测评任务截止日早于生成日（12-14 生成、要求 12-12 前完成）的错误数据先纠正，
        // 新逻辑已在 AssessmentService 里兜底，这里只补历史
        try {
            int fixedTasks = jdbcTemplate.update("UPDATE edu_assessment_task SET due_date = DATEADD('DAY', 2, CAST(created_at AS DATE)) "
                    + "WHERE due_date IS NOT NULL AND created_at IS NOT NULL AND due_date < CAST(created_at AS DATE)");
            if (fixedTasks > 0) {
                log.info("assessment task due dates fixed: {}", fixedTasks);
            }
        } catch (Exception e) {
            log.warn("assessment due date backfill skipped: {}", e.getMessage());
        }
        // 家长消息中心里的同批历史通知：把「请在 过去日期 前」改成「请在收到后尽快」，不再展示已过期的截止日
        try {
            java.util.regex.Pattern pattern = java.util.regex.Pattern.compile("请在 (\\d{4}-\\d{2}-\\d{2}) 前陪同");
            int fixedMessages = 0;
            for (java.util.Map<String, Object> row : jdbcTemplate.queryForList(
                    "SELECT id, content, created_at FROM msg_notification WHERE type = 'ASSESSMENT' "
                            + "AND content LIKE '%请在 % 前陪同%'")) {
                String content = row.get("content") == null ? null : String.valueOf(row.get("content"));
                Object createdAt = row.get("created_at");
                if (content == null || createdAt == null) {
                    continue;
                }
                java.util.regex.Matcher matcher = pattern.matcher(content);
                if (!matcher.find()) {
                    continue;
                }
                java.time.LocalDate due = java.time.LocalDate.parse(matcher.group(1));
                java.time.LocalDate created = createdAt instanceof java.sql.Timestamp stamp
                        ? stamp.toLocalDateTime().toLocalDate()
                        : java.time.LocalDate.parse(String.valueOf(createdAt).substring(0, 10));
                if (!due.isBefore(created)) {
                    continue;
                }
                String fixed = content.substring(0, matcher.start()) + "请在收到后尽快陪同"
                        + content.substring(matcher.end());
                jdbcTemplate.update("UPDATE msg_notification SET content = ? WHERE id = ?", fixed, row.get("id"));
                fixedMessages++;
            }
            if (fixedMessages > 0) {
                log.info("assessment notifications rewritten: {}", fixedMessages);
            }
        } catch (Exception e) {
            log.warn("notification due date backfill skipped: {}", e.getMessage());
        }
        // 历史「反馈未被查看 / 待发送」待办：未指派责任老师的那条在标题上标注，
        // 与老师侧的同一学员提醒区分开，避免被当成重复任务
        try {
            int tagged = jdbcTemplate.update("UPDATE sys_todo SET title = CONCAT(title, '（未指派老师）') "
                    + "WHERE type IN ('FEEDBACK_UNREAD', 'FEEDBACK_UNSENT') AND assignee_id IS NULL "
                    + "AND status = 'PENDING' AND title NOT LIKE '%（未指派老师）%'");
            if (tagged > 0) {
                log.info("unassigned feedback todos tagged: {}", tagged);
            }
        } catch (Exception e) {
            log.warn("feedback todo tag skipped: {}", e.getMessage());
        }
        // 历史退费级联补齐：早期退费只改订单状态，发票没红冲、合同没作废、优惠使用记录没回滚
        try {
            int invoices = jdbcTemplate.update("UPDATE edu_invoice SET status = 'VOIDED', issued_at = CURRENT_TIMESTAMP, "
                    + "remark = '订单整单退费，发票红冲（历史数据补录）' "
                    + "WHERE status IN ('APPLIED', 'ISSUED') "
                    + "AND order_id IN (SELECT id FROM edu_order WHERE status = 'REFUNDED')");
            int contracts = jdbcTemplate.update("UPDATE edu_contract SET status = 'VOID', updated_at = CURRENT_TIMESTAMP "
                    + "WHERE status <> 'VOID' AND order_id IN (SELECT id FROM edu_order WHERE status = 'REFUNDED')");
            int applies = jdbcTemplate.update("DELETE FROM edu_promotion_apply "
                    + "WHERE order_id IN (SELECT id FROM edu_order WHERE status = 'REFUNDED')");
            if (invoices + contracts + applies > 0) {
                log.info("refund cascade backfilled: invoices={}, contracts={}, promotionApplies={}",
                        invoices, contracts, applies);
            }
        } catch (Exception e) {
            log.warn("refund cascade backfill skipped: {}", e.getMessage());
        }
        log.info("payment / contract / invoice schema ready");
    }

    /**
     * MySQL 不支持 CREATE INDEX IF NOT EXISTS，退回普通写法靠报错保证幂等
     */
    private void alter(String sql) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception e) {
            String fallback = sql.replace("CREATE INDEX IF NOT EXISTS", "CREATE INDEX")
                    .replace("CREATE UNIQUE INDEX IF NOT EXISTS", "CREATE UNIQUE INDEX");
            try {
                jdbcTemplate.execute(fallback);
            } catch (Exception ignored) {
                log.debug("payment alter skipped: {}", ignored.getMessage());
            }
        }
    }
}
